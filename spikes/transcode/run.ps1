# Spike 6: runs one conversion task on Fargate Spot, waits for it and saves its data
# in results/. It creates a paid task. Usage: README.md.
param(
    [Parameter(Mandatory)] [ValidateSet("2vcpu", "4vcpu")] [string] $Size,
    [Parameter(Mandatory)] [ValidatePattern("^[A-Za-z0-9._-]+$")] [string] $File,
    [Parameter(Mandatory)] [ValidatePattern("^[a-z0-9-]+$")] [string] $Name,
    [ValidateSet("superfast", "veryfast", "faster")] [string] $Preset = "veryfast",

    # Interruption test: stops the task this long after the conversion starts.
    [ValidateRange(0, 44)] [double] $StopAfterMinutes = 0
)

$ErrorActionPreference = "Stop"

$region = "us-east-1"
$maxMinutes = 65
$prefix = "youtube-clone-spike6"

# USD per hour in us-east-1. Check them on the day of the test (README.md).
$vcpuPrice = 0.0125071
$memoryPrice = 0.00137337
$ipv4Price = 0.005
$sizes = @{
    "2vcpu" = @{ Cpu = 2; Memory = 4 }
    "4vcpu" = @{ Cpu = 4; Memory = 8 }
}

# Runs the AWS CLI and returns its JSON answer, or stops the script if it fails.
function Invoke-AwsJson {
    $text = & aws @args --region $region --output json
    if ($LASTEXITCODE -ne 0) { throw "This command failed: aws $($args[0]) $($args[1])" }
    if ($text) { $text -join "`n" | ConvertFrom-Json }
}

function Get-Seconds($From, $To) {
    if (-not $From -or -not $To) { return $null }
    $culture = [Globalization.CultureInfo]::InvariantCulture
    $seconds = ([DateTimeOffset]::Parse($To, $culture) - [DateTimeOffset]::Parse($From, $culture)).TotalSeconds
    [Math]::Round($seconds, 1)
}

function Save-Text($Path, $Text) {
    # UTF-8 without BOM: the AWS CLI rejects a BOM.
    [IO.File]::WriteAllText($Path, $Text, (New-Object Text.UTF8Encoding $false))
}

# ---------------------------------------------------------------------------
# Start
# ---------------------------------------------------------------------------
$stackJson = & tofu "-chdir=$PSScriptRoot/infra" output -json
if ($LASTEXITCODE -ne 0) { throw "Could not read the outputs of the stack" }
$stack = $stackJson -join "`n" | ConvertFrom-Json
if (-not $stack.cluster) { throw "The stack has no outputs. Apply it first." }
$cluster = $stack.cluster.value

foreach ($other in $sizes.Keys) {
    $running = Invoke-AwsJson ecs list-tasks --cluster $cluster --family "$prefix-$other"
    if ($running.taskArns.Count -gt 0) { throw "Another task of the spike is running. Only one at a time." }
}

$results = Join-Path $PSScriptRoot "results"
New-Item -ItemType Directory -Force $results | Out-Null
$base = Join-Path $results ("{0}-{1}" -f $Name, (Get-Date -Format "yyyyMMdd-HHmmss"))

# In a file, because PowerShell 5.1 removes the quotes of a JSON argument.
$overrides = @{
    containerOverrides = @(
        @{ name = "transcode"; command = @("--input", $File, "--name", $Name, "--preset", $Preset) }
    )
}
Save-Text "$base.overrides.json" ($overrides | ConvertTo-Json -Depth 5)

$subnets = $stack.subnet_ids.value -join ","
$network = "awsvpcConfiguration={subnets=[$subnets],securityGroups=[$($stack.security_group_id.value)],assignPublicIp=ENABLED}"
$taskArn = $null
$finished = $false
$stoppedByScript = $false

try {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $answer = Invoke-AwsJson ecs run-task --cluster $cluster --task-definition "$prefix-$Size" --count 1 `
        --capacity-provider-strategy "capacityProvider=FARGATE_SPOT,weight=1" `
        --network-configuration $network --overrides "file://$base.overrides.json"
    if ($answer.tasks.Count -eq 0) { throw "ECS did not start the task: $($answer.failures[0].reason)" }
    $taskArn = $answer.tasks[0].taskArn
    $taskId = $taskArn.Split("/")[-1]
    Write-Host "Task $taskId started. Ctrl+C stops it."

    # -----------------------------------------------------------------------
    # Wait
    # -----------------------------------------------------------------------
    $converting = $null
    $lastStatus = ""
    while ($true) {
        Start-Sleep -Seconds 10
        $task = (Invoke-AwsJson ecs describe-tasks --cluster $cluster --tasks $taskArn).tasks[0]
        if ($task.lastStatus -ne $lastStatus) {
            $lastStatus = $task.lastStatus
            Write-Host ("{0,5:N1} min  {1}" -f $clock.Elapsed.TotalMinutes, $lastStatus)
        }
        if ($lastStatus -eq "STOPPED") { $finished = $true; break }
        if ($stoppedByScript) { continue }

        if ($StopAfterMinutes -gt 0 -and -not $converting -and $lastStatus -eq "RUNNING") {
            $found = Invoke-AwsJson logs filter-log-events --log-group-name $stack.log_group.value `
                --log-stream-name-prefix "spike6/transcode/$taskId" --filter-pattern "convert_started"
            if ($found.events.Count -gt 0) {
                $converting = [Diagnostics.Stopwatch]::StartNew()
                Write-Host "The conversion started. The task will be stopped in $StopAfterMinutes min."
            }
        }

        $reason = $null
        if ($converting -and $converting.Elapsed.TotalMinutes -ge $StopAfterMinutes) { $reason = "Spike 6 interruption test" }
        if ($clock.Elapsed.TotalMinutes -ge $maxMinutes) { $reason = "Spike 6 time limit" }
        if ($reason) {
            Write-Host "Stopping the task: $reason"
            Invoke-AwsJson ecs stop-task --cluster $cluster --task $taskArn --reason $reason | Out-Null
            $stoppedByScript = $true
        }
    }
}
finally {
    # Also after an error or Ctrl+C.
    if ($taskArn -and -not $finished -and -not $stoppedByScript) {
        Write-Host "Stopping the task before leaving"
        & aws ecs stop-task --region $region --cluster $cluster --task $taskArn --query "task.desiredStatus" --output text | Out-Host
        if ($LASTEXITCODE -ne 0) { Write-Warning "The task may still be running. Stop it with the cleanup commands of README.md." }
    }
}

# ---------------------------------------------------------------------------
# Save the data. ECS forgets a stopped task after about an hour.
# ---------------------------------------------------------------------------
Save-Text "$base.task.json" ($task | ConvertTo-Json -Depth 20)

$billed = Get-Seconds $task.pullStartedAt $task.stoppedAt
$cost = $null
if ($null -ne $billed) {
    $hours = [Math]::Max($billed, 60) / 3600
    $cost = $hours * ($sizes[$Size].Cpu * $vcpuPrice + $sizes[$Size].Memory * $memoryPrice + $ipv4Price)
    $cost = [Math]::Round($cost, 5)
}

# No account ID here, so these values can be copied to README.md.
$summary = [ordered]@{
    name                = $Name
    size                = $Size
    file                = $File
    preset              = $Preset
    exitCode            = $task.containers[0].exitCode
    stopCode            = $task.stopCode
    stoppedReason       = $task.stoppedReason
    pullSeconds         = Get-Seconds $task.pullStartedAt $task.pullStoppedAt
    billedSeconds       = $billed
    stopToExitSeconds   = Get-Seconds $task.stoppingAt $task.executionStoppedAt
    costUsd             = $cost
}
Save-Text "$base.summary.json" ($summary | ConvertTo-Json)
[pscustomobject]$summary | Format-List | Out-Host

# The last lines can take a few seconds to arrive.
Start-Sleep -Seconds 10
$log = Invoke-AwsJson logs get-log-events --log-group-name $stack.log_group.value `
    --log-stream-name "spike6/transcode/$taskId" --start-from-head
$messages = @($log.events | ForEach-Object { $_.message })
Save-Text "$base.log" (($messages -join "`n") + "`n")
$messages | Select-String '"event": "(result|failed|sigterm_received|stopped|task_timeout)"' | ForEach-Object { Write-Host $_.Line }
Write-Host "Saved in $base.*"
