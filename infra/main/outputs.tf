output "backend_repository_url" {
  description = "ECR repository of the API image."
  value       = aws_ecr_repository.backend.repository_url
}

output "ecs_cluster_name" {
  description = "ECS cluster, to switch the API on and off."
  value       = aws_ecs_cluster.main.name
}

output "api_service_name" {
  description = "ECS service of the API, to switch it on and off."
  value       = aws_ecs_service.api.name
}
