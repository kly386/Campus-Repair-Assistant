USE campus_repair;

CREATE TABLE IF NOT EXISTS `ai_parse_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `parse_id` VARCHAR(64) NOT NULL,
  `user_id` BIGINT DEFAULT NULL,
  `raw_request` TEXT,
  `raw_response` TEXT,
  `parsed_result` TEXT,
  `model_version` VARCHAR(255) DEFAULT NULL,
  `latency_ms` INT DEFAULT NULL,
  `is_mock` TINYINT UNSIGNED NOT NULL DEFAULT 0,
  `degraded` TINYINT UNSIGNED NOT NULL DEFAULT 0,
  `submit_order_id` BIGINT DEFAULT NULL,
  `submit_confirmed` TINYINT UNSIGNED DEFAULT NULL,
  `user_edits` TEXT,
  `gmt_create` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `gmt_modified` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ai_parse_log_parse_id` (`parse_id`),
  KEY `idx_ai_parse_log_user` (`user_id`),
  KEY `idx_ai_parse_log_order` (`submit_order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
