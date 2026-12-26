# Public entry of the API: API Gateway -> VPC Link -> Cloud Map -> ECS task
# (arch section 3). Same design as spikes/spike1-network.

# ---------------------------------------------------------------------------
# Cloud Map: where API Gateway finds the IP and port of the task
# ---------------------------------------------------------------------------
# Creates a Route 53 private hosted zone, billed monthly.
resource "aws_service_discovery_private_dns_namespace" "main" {
  name        = "youtube-clone.local"
  description = "Private names of the application"
  vpc         = aws_vpc.main.id
}

# ECS registers and removes the task by itself.
resource "aws_service_discovery_service" "api" {
  name = "api"

  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.main.id
    routing_policy = "MULTIVALUE"

    # SRV includes the port, which API Gateway needs.
    dns_records {
      type = "SRV"
      ttl  = 10
    }
  }

  # "tofu destroy" must work even if a task is still registered.
  force_destroy = true
}

# ---------------------------------------------------------------------------
# API Gateway
# ---------------------------------------------------------------------------
# No CORS: the site and the API share the CloudFront domain.
resource "aws_apigatewayv2_api" "main" {
  name          = "youtube-clone-api"
  protocol_type = "HTTP"
}

# Its subnets and security groups cannot be changed later, only replaced.
resource "aws_apigatewayv2_vpc_link" "main" {
  name               = "youtube-clone"
  subnet_ids         = [for subnet in aws_subnet.public : subnet.id]
  security_group_ids = [aws_security_group.vpc_link.id]
}

resource "aws_apigatewayv2_integration" "api" {
  api_id             = aws_apigatewayv2_api.main.id
  integration_type   = "HTTP_PROXY"
  integration_method = "ANY"
  integration_uri    = aws_service_discovery_service.api.arn
  connection_type    = "VPC_LINK"
  connection_id      = aws_apigatewayv2_vpc_link.main.id
}

# {proxy+} does not match the bare /api, so both routes are needed.
resource "aws_apigatewayv2_route" "api_root" {
  api_id    = aws_apigatewayv2_api.main.id
  route_key = "ANY /api"
  target    = "integrations/${aws_apigatewayv2_integration.api.id}"
}

resource "aws_apigatewayv2_route" "api_proxy" {
  api_id    = aws_apigatewayv2_api.main.id
  route_key = "ANY /api/{proxy+}"
  target    = "integrations/${aws_apigatewayv2_integration.api.id}"
}

resource "aws_apigatewayv2_stage" "default" {
  api_id      = aws_apigatewayv2_api.main.id
  name        = "$default"
  auto_deploy = true

  # Shared by all visitors, not per user. Requests over the limit get a 429 and
  # do not reach the API.
  default_route_settings {
    throttling_rate_limit  = 10
    throttling_burst_limit = 20
  }
}
