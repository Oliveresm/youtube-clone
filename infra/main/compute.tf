# API service on ECS Fargate Spot (arch sections 3 and 8).
locals {
  # Shared by the task definition and the service.
  api_container_name = "api"

  # Names of the resources of storage.tf and queues.tf, shared with the variables
  # and permissions of the API.
  raw_bucket_name       = "youtube-clone-raw-videos-${var.aws_account_id}"
  processed_bucket_name = "youtube-clone-processed-videos-${var.aws_account_id}"
  status_queue_name     = "youtube-clone-status"

  status_queue_url = "https://sqs.${var.aws_region}.amazonaws.com/${var.aws_account_id}/${local.status_queue_name}"
}

# ---------------------------------------------------------------------------
# Image repository
# ---------------------------------------------------------------------------
resource "aws_ecr_repository" "backend" {
  name = "youtube-clone-backend"

  # A tag always means the same image, so going back to an old tag is reliable.
  image_tag_mutability = "IMMUTABLE"

  # "tofu destroy" must work without manual steps.
  force_delete = true
}

# Old images are billed by size.
resource "aws_ecr_lifecycle_policy" "backend" {
  repository = aws_ecr_repository.backend.name

  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Expire untagged images after 1 day"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 1
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Keep only the last 5 images"
        selection = {
          tagStatus   = "any"
          countType   = "imageCountMoreThan"
          countNumber = 5
        }
        action = { type = "expire" }
      },
    ]
  })
}

# ---------------------------------------------------------------------------
# Logs and configuration
# ---------------------------------------------------------------------------
resource "aws_cloudwatch_log_group" "api" {
  name              = "/ecs/youtube-clone-api"
  retention_in_days = 7
}

# Not a credential, so it is a plain String. Its value is in the state, never in
# the repository. The API reads it only when it starts: restart the task after a change.
resource "aws_ssm_parameter" "admin_firebase_uids" {
  name        = "/youtube-clone/admin-firebase-uids"
  description = "Firebase UIDs of the admins, separated by commas"
  type        = "String"
  tier        = "Standard"
  value       = var.admin_firebase_uids
}

# ---------------------------------------------------------------------------
# Cluster: Fargate Spot only
# ---------------------------------------------------------------------------
resource "aws_ecs_cluster" "main" {
  name = "youtube-clone"

  # Billed per metric. Explicit, because the account default could enable it.
  setting {
    name  = "containerInsights"
    value = "disabled"
  }
}

resource "aws_ecs_cluster_capacity_providers" "main" {
  cluster_name       = aws_ecs_cluster.main.name
  capacity_providers = ["FARGATE_SPOT"]
}

# ---------------------------------------------------------------------------
# Task
# ---------------------------------------------------------------------------
resource "aws_ecs_task_definition" "api" {
  family                   = "youtube-clone-api"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 512
  memory                   = 1024
  execution_role_arn       = aws_iam_role.api_execution.arn
  task_role_arn            = aws_iam_role.api_task.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  container_definitions = jsonencode([
    {
      name      = local.api_container_name
      image     = "${aws_ecr_repository.backend.repository_url}:${var.api_image_tag}"
      essential = true

      portMappings = [
        {
          containerPort = local.api_port
          hostPort      = local.api_port
          protocol      = "tcp"
        },
      ]

      environment = [
        { name = "AWS_REGION", value = var.aws_region },
        { name = "DB_URL", value = "jdbc:postgresql://${aws_db_instance.main.address}:${local.database_port}/${local.database_name}?sslmode=require" },
        { name = "DB_USERNAME", value = local.database_username },
        { name = "FIREBASE_PROJECT_ID", value = var.firebase_project_id },
        { name = "PROCESSED_BUCKET", value = local.processed_bucket_name },
        { name = "RAW_BUCKET", value = local.raw_bucket_name },
        { name = "STATUS_QUEUE_URL", value = local.status_queue_url },
      ]

      # Read from SSM by the execution role when the task starts.
      secrets = [
        { name = "ADMIN_FIREBASE_UIDS", valueFrom = aws_ssm_parameter.admin_firebase_uids.arn },
        { name = "DB_PASSWORD", valueFrom = aws_ssm_parameter.database_password.arn },
      ]

      # Liveness does not check the database, so ECS does not restart a running
      # API while RDS is down.
      healthCheck = {
        command     = ["CMD-SHELL", "curl -f http://localhost:${local.api_port}/api/actuator/health/liveness || exit 1"]
        interval    = 30
        timeout     = 5
        retries     = 3
        startPeriod = 90
      }

      # The status consumer takes up to 25 s to finish its message.
      stopTimeout = 30

      logConfiguration = {
        logDriver = "awslogs"
        options = {
          "awslogs-group"         = aws_cloudwatch_log_group.api.name
          "awslogs-region"        = var.aws_region
          "awslogs-stream-prefix" = "api"
        }
      }
    },
  ])
}

# ---------------------------------------------------------------------------
# Service
# ---------------------------------------------------------------------------
resource "aws_ecs_service" "api" {
  name            = "youtube-clone-api"
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.api.arn

  # Created switched off. It is switched on and off outside OpenTofu, together
  # with RDS, and an apply must not change it (see ignore_changes below).
  desired_count = 0

  # At most one task, also during a deployment: ECS stops the old one before it
  # starts the new one. Zone rebalancing would do the opposite.
  deployment_minimum_healthy_percent = 0
  deployment_maximum_percent         = 100
  availability_zone_rebalancing      = "DISABLED"

  enable_execute_command = false

  capacity_provider_strategy {
    capacity_provider = "FARGATE_SPOT"
    weight            = 1
  }

  network_configuration {
    subnets          = [for subnet in aws_subnet.public : subnet.id]
    security_groups  = [aws_security_group.api.id]
    assign_public_ip = true
  }

  # Lets API Gateway find the task. Changing it restarts a running API.
  service_registries {
    registry_arn = aws_service_discovery_service.api.arn
    port         = local.api_port
  }

  lifecycle {
    ignore_changes = [desired_count]
  }

  # The service needs the capacity provider, and its tasks need the permissions.
  # On destroy, the tasks stop before these are removed.
  depends_on = [
    aws_ecs_cluster_capacity_providers.main,
    aws_iam_role_policy.api_execution,
    aws_iam_role_policy.api_task,
  ]
}
