output "backend_repository_url" {
  description = "ECR repository of the API image."
  value       = aws_ecr_repository.backend.repository_url
}

output "worker_repository_url" {
  description = "ECR repository of the worker image."
  value       = aws_ecr_repository.worker.repository_url
}

output "ecs_cluster_name" {
  description = "ECS cluster, to switch the API on and off."
  value       = aws_ecs_cluster.main.name
}

output "api_service_name" {
  description = "ECS service of the API, to switch it on and off."
  value       = aws_ecs_service.api.name
}

output "api_base_url" {
  description = "Public URL of API Gateway, without a final slash. Every API path starts with /api."
  value       = trimsuffix(aws_apigatewayv2_stage.default.invoke_url, "/")
}

output "site_url" {
  description = "Public URL of the site, without a final slash."
  value       = local.site_url
}
