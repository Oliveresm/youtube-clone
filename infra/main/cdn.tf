# Public entry of the whole site: one CloudFront distribution with three
# destinations (arch section 4). Same design as spikes/spike4-cloudfront.

# Signs the requests to the buckets, which stay private.
resource "aws_cloudfront_origin_access_control" "s3" {
  name                              = "youtube-clone-s3"
  description                       = "Access to the private buckets"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

resource "aws_cloudfront_function" "spa_rewrite" {
  name    = "youtube-clone-spa-rewrite"
  comment = "Sends page routes to /index.html"
  runtime = "cloudfront-js-2.0"
  publish = true

  # Git can change the line endings on Windows, which would look like a new version.
  code = replace(file("${path.module}/functions/spa_rewrite.js"), "\r\n", "\n")
}

# ---------------------------------------------------------------------------
# Policies managed by AWS
# ---------------------------------------------------------------------------
data "aws_cloudfront_cache_policy" "optimized" {
  name = "Managed-CachingOptimized"
}

# It also keeps CloudFront from caching the errors of the API.
data "aws_cloudfront_cache_policy" "disabled" {
  name = "Managed-CachingDisabled"
}

# Forwards Authorization. API Gateway answers 403 if it receives the viewer Host.
data "aws_cloudfront_origin_request_policy" "all_viewer_except_host" {
  name = "Managed-AllViewerExceptHostHeader"
}

# ---------------------------------------------------------------------------
# Response headers
# ---------------------------------------------------------------------------
locals {
  hsts_max_age_seconds = 31536000 # 1 year
}

resource "aws_cloudfront_response_headers_policy" "site" {
  name    = "youtube-clone-site"
  comment = "Security headers of the web page"

  security_headers_config {
    strict_transport_security {
      access_control_max_age_sec = local.hsts_max_age_seconds
      override                   = true
    }

    content_type_options {
      override = true
    }

    frame_options {
      frame_option = "DENY"
      override     = true
    }

    referrer_policy {
      referrer_policy = "strict-origin-when-cross-origin"
      override        = true
    }

    # Does not limit scripts or connections yet: T6.2 completes it, when it can be
    # tested with the Google sign-in.
    content_security_policy {
      content_security_policy = "frame-ancestors 'none'; base-uri 'self'; object-src 'none'"
      override                = true
    }
  }

  custom_headers_config {
    # "same-origin" would break the pop-up window of the Google sign-in.
    items {
      header   = "Cross-Origin-Opener-Policy"
      value    = "same-origin-allow-popups"
      override = true
    }
  }
}

resource "aws_cloudfront_response_headers_policy" "videos" {
  name    = "youtube-clone-videos"
  comment = "Security headers and CORS of the videos"

  security_headers_config {
    strict_transport_security {
      access_control_max_age_sec = local.hsts_max_age_seconds
      override                   = true
    }

    content_type_options {
      override = true
    }
  }

  # Local development only: the deployed site and the videos share the domain.
  cors_config {
    access_control_allow_credentials = false
    origin_override                  = true

    access_control_allow_headers {
      items = ["*"]
    }

    access_control_allow_methods {
      items = ["GET", "HEAD", "OPTIONS"]
    }

    access_control_allow_origins {
      items = [local.dev_site_origin]
    }
  }
}

# ---------------------------------------------------------------------------
# Distribution
# ---------------------------------------------------------------------------
# No custom_error_response: it applies to the three destinations and would hide
# the real errors of the API and the videos. No default_root_object: the function
# handles "/".
resource "aws_cloudfront_distribution" "main" {
  comment = "youtube-clone"
  enabled = true

  # The cheapest one: edge locations of North America and Europe.
  price_class = "PriceClass_100"

  origin {
    origin_id                = "frontend"
    domain_name              = aws_s3_bucket.frontend.bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.s3.id
  }

  origin {
    origin_id                = "videos"
    domain_name              = aws_s3_bucket.processed_videos.bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.s3.id
  }

  origin {
    origin_id   = "api"
    domain_name = trimprefix(aws_apigatewayv2_api.main.api_endpoint, "https://")

    custom_origin_config {
      http_port              = 80
      https_port             = 443
      origin_protocol_policy = "https-only"
      origin_ssl_protocols   = ["TLSv1.2"]
    }
  }

  # The site. The only destination with the function.
  default_cache_behavior {
    target_origin_id           = "frontend"
    viewer_protocol_policy     = "redirect-to-https"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    cache_policy_id            = data.aws_cloudfront_cache_policy.optimized.id
    response_headers_policy_id = aws_cloudfront_response_headers_policy.site.id
    compress                   = true

    function_association {
      event_type   = "viewer-request"
      function_arn = aws_cloudfront_function.spa_rewrite.arn
    }
  }

  # The answers of the API pass unchanged. HTTP is rejected, not redirected: the
  # request would already have sent its token unencrypted.
  ordered_cache_behavior {
    path_pattern             = "/api/*"
    target_origin_id         = "api"
    viewer_protocol_policy   = "https-only"
    allowed_methods          = ["GET", "HEAD", "OPTIONS", "PUT", "POST", "PATCH", "DELETE"]
    cached_methods           = ["GET", "HEAD"]
    cache_policy_id          = data.aws_cloudfront_cache_policy.disabled.id
    origin_request_policy_id = data.aws_cloudfront_origin_request_policy.all_viewer_except_host.id
  }

  ordered_cache_behavior {
    path_pattern               = "/videos/*"
    target_origin_id           = "videos"
    viewer_protocol_policy     = "redirect-to-https"
    allowed_methods            = ["GET", "HEAD", "OPTIONS"]
    cached_methods             = ["GET", "HEAD"]
    cache_policy_id            = data.aws_cloudfront_cache_policy.optimized.id
    response_headers_policy_id = aws_cloudfront_response_headers_policy.videos.id
    compress                   = true
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  # AWS fixes the minimum TLS version of this certificate (arch section 4).
  viewer_certificate {
    cloudfront_default_certificate = true
  }
}
