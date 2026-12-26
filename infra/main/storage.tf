# Buckets (arch section 4). The names of the video buckets are in compute.tf,
# because the API uses them too.

# "tofu destroy" must work without manual steps, so force_destroy deletes the files
# too. Destroying or replacing a bucket loses its videos: there is no other copy.
resource "aws_s3_bucket" "raw_videos" {
  bucket        = local.raw_bucket_name
  force_destroy = true
}

resource "aws_s3_bucket" "processed_videos" {
  bucket        = local.processed_bucket_name
  force_destroy = true
}

# Static files of the site. OpenTofu does not manage them.
resource "aws_s3_bucket" "frontend" {
  bucket        = "youtube-clone-frontend-hosting-${var.aws_account_id}"
  force_destroy = true
}

# ---------------------------------------------------------------------------
# Security: the same for every bucket
# ---------------------------------------------------------------------------
locals {
  private_buckets = {
    raw_videos = {
      id  = aws_s3_bucket.raw_videos.id
      arn = aws_s3_bucket.raw_videos.arn
    }
    processed_videos = {
      id  = aws_s3_bucket.processed_videos.id
      arn = aws_s3_bucket.processed_videos.arn
    }
    frontend = {
      id  = aws_s3_bucket.frontend.id
      arn = aws_s3_bucket.frontend.arn
    }
  }
}

resource "aws_s3_bucket_public_access_block" "private" {
  for_each = local.private_buckets

  bucket = each.value.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# Turns ACLs off: only policies give access.
resource "aws_s3_bucket_ownership_controls" "private" {
  for_each = local.private_buckets

  bucket = each.value.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "private" {
  for_each = local.private_buckets

  bucket = each.value.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

data "aws_iam_policy_document" "tls_only" {
  for_each = local.private_buckets

  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]
    resources = [
      each.value.arn,
      "${each.value.arn}/*",
    ]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

# The same policy plus read access for CloudFront, only through our distribution.
data "aws_iam_policy_document" "cloudfront_read" {
  for_each = toset(["frontend", "processed_videos"])

  source_policy_documents = [data.aws_iam_policy_document.tls_only[each.key].json]

  statement {
    sid       = "AllowCloudFrontRead"
    effect    = "Allow"
    actions   = ["s3:GetObject"]
    resources = ["${local.private_buckets[each.key].arn}/*"]

    principals {
      type        = "Service"
      identifiers = ["cloudfront.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "AWS:SourceArn"
      values   = [aws_cloudfront_distribution.main.arn]
    }
  }

  # Makes S3 answer 404 instead of 403 when a file does not exist.
  statement {
    sid       = "AllowCloudFrontList"
    effect    = "Allow"
    actions   = ["s3:ListBucket"]
    resources = [local.private_buckets[each.key].arn]

    principals {
      type        = "Service"
      identifiers = ["cloudfront.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "AWS:SourceArn"
      values   = [aws_cloudfront_distribution.main.arn]
    }
  }
}

resource "aws_s3_bucket_policy" "raw_videos" {
  bucket = aws_s3_bucket.raw_videos.id
  policy = data.aws_iam_policy_document.tls_only["raw_videos"].json

  # Public access block must be in place before a policy is attached.
  depends_on = [aws_s3_bucket_public_access_block.private]
}

# A bucket has only one policy, so this one holds all its rules.
resource "aws_s3_bucket_policy" "processed_videos" {
  bucket = aws_s3_bucket.processed_videos.id
  policy = data.aws_iam_policy_document.cloudfront_read["processed_videos"].json

  depends_on = [aws_s3_bucket_public_access_block.private]
}

resource "aws_s3_bucket_policy" "frontend" {
  bucket = aws_s3_bucket.frontend.id
  policy = data.aws_iam_policy_document.cloudfront_read["frontend"].json

  depends_on = [aws_s3_bucket_public_access_block.private]
}

# ---------------------------------------------------------------------------
# Lifecycle. Incomplete multipart uploads are billed but do not appear as files.
# ---------------------------------------------------------------------------
resource "aws_s3_bucket_lifecycle_configuration" "raw_videos" {
  bucket = aws_s3_bucket.raw_videos.id

  rule {
    id     = "expire-uploads"
    status = "Enabled"

    filter {
      prefix = "raw/"
    }

    expiration {
      days = 7
    }
  }

  rule {
    id     = "expire-claims"
    status = "Enabled"

    filter {
      prefix = "claims/"
    }

    expiration {
      days = 7
    }
  }

  rule {
    id     = "abort-incomplete-uploads"
    status = "Enabled"

    filter {}

    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

# Converted videos never expire.
resource "aws_s3_bucket_lifecycle_configuration" "processed_videos" {
  bucket = aws_s3_bucket.processed_videos.id

  rule {
    id     = "abort-incomplete-uploads"
    status = "Enabled"

    filter {}

    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

# ---------------------------------------------------------------------------
# CORS: lets the page read the answer of S3 to an upload. It is not an access
# control (arch section 8).
# ---------------------------------------------------------------------------
locals {
  site_url        = "https://${aws_cloudfront_distribution.main.domain_name}"
  dev_site_origin = "http://localhost:5173"
}

resource "aws_s3_bucket_cors_configuration" "raw_videos" {
  bucket = aws_s3_bucket.raw_videos.id

  cors_rule {
    allowed_methods = ["POST"]
    allowed_origins = [local.site_url, local.dev_site_origin]
  }
}
