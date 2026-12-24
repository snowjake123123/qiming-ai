-- 启明AI · 教育机构 AI 员工平台
-- MySQL 8.0 初始化脚本

CREATE TABLE IF NOT EXISTS sys_org (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL,
  code VARCHAR(32),
  contact_name VARCHAR(32),
  contact_phone VARCHAR(32),
  category VARCHAR(24) DEFAULT 'ENGLISH' COMMENT 'ENGLISH/ART/DANCE/CALLIGRAPHY/MUSIC/STEM/OTHER',
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_org_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sys_user (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  name VARCHAR(32) NOT NULL,
  username VARCHAR(32) NOT NULL,
  password VARCHAR(160) NOT NULL,
  role VARCHAR(16) NOT NULL COMMENT 'BOSS/SALES/TEACHER/PARENT/PLATFORM_ADMIN',
  student_id BIGINT COMMENT '家长账号绑定的学员',
  campus_id BIGINT COMMENT '员工所属校区，由 CampusSchemaMigration 维护',
  phone VARCHAR(32),
  title VARCHAR(32),
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  handover_to_id BIGINT COMMENT '离职交接去向，由 P1DormantHandoverSchemaMigration 维护',
  handover_at DATETIME,
  last_login_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS crm_lead (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  child_name VARCHAR(32) NOT NULL,
  parent_name VARCHAR(32),
  phone VARCHAR(32),
  phone_history TEXT,
  source VARCHAR(100) NOT NULL COMMENT 'DOUYIN/WECHAT/REFERRAL/WALKIN/MEITUAN',
  stage VARCHAR(16) NOT NULL DEFAULT 'NEW' COMMENT 'NEW/CONTACTED/BOOKED/ARRIVED/TRIAL/SIGNED/LOST',
  intent_level CHAR(1) DEFAULT 'C' COMMENT 'A/B/C/D',
  owner_id BIGINT,
  next_follow_date DATE,
  remark VARCHAR(500),
  student_id BIGINT,
  last_follow_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  KEY idx_lead_org_stage (org_id, stage),
  KEY idx_lead_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS crm_call_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  lead_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  call_at DATETIME NOT NULL,
  result VARCHAR(32) NOT NULL COMMENT 'connected_intent/connected_no_intent/no_answer/wechat_added',
  next_follow DATE,
  remark_raw VARCHAR(500),
  objection VARCHAR(32),
  intent_level CHAR(1),
  ai_next_action VARCHAR(200),
  filled_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  KEY idx_call_lead (lead_id),
  KEY idx_call_user (user_id, call_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_course (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  name VARCHAR(64) NOT NULL,
  category VARCHAR(32),
  subject VARCHAR(24) COMMENT '学科，空则跟随机构品类',
  level VARCHAR(32),
  age_range VARCHAR(32),
  total_lessons INT DEFAULT 0,
  description VARCHAR(500),
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ARCHIVED',
  created_at DATETIME,
  updated_at DATETIME,
  KEY idx_course_org (org_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_class (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  name VARCHAR(32) NOT NULL,
  teacher_id BIGINT,
  course_id BIGINT,
  course_name VARCHAR(64),
  unit_name VARCHAR(64),
  schedule_text VARCHAR(64),
  student_count INT DEFAULT 0,
  room_id BIGINT,
  capacity INT DEFAULT 12
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_student (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  name VARCHAR(32) NOT NULL,
  birthday DATE,
  gender VARCHAR(8),
  class_id BIGINT,
  parent_name VARCHAR(32),
  parent_phone VARCHAR(32),
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/RISK/LOST',
  enroll_end_date DATE,
  total_lessons INT DEFAULT 0,
  used_lessons INT DEFAULT 0,
  last_study_date DATE,
  continue_sign_days INT DEFAULT 0,
  rank_level VARCHAR(16),
  avatar_color VARCHAR(16),
  wechat_openid VARCHAR(128),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_student_org (org_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_lesson (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  class_id BIGINT NOT NULL,
  course_id BIGINT,
  course_name VARCHAR(64),
  unit_name VARCHAR(64),
  lesson_date DATE NOT NULL,
  start_time VARCHAR(8),
  end_time VARCHAR(8),
  teacher_id BIGINT,
  status VARCHAR(16) NOT NULL DEFAULT 'PLANNED' COMMENT 'PLANNED/FINISHED',
  room_id BIGINT,
  KEY idx_lesson_date (org_id, lesson_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_attendance (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  lesson_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PRESENT' COMMENT 'PRESENT/LATE/ABSENT/LEAVE',
  late_minutes INT,
  checked_at DATETIME,
  UNIQUE KEY uk_lesson_student (lesson_id, student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_material (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  course_id BIGINT NOT NULL,
  name VARCHAR(120) NOT NULL,
  type VARCHAR(16) NOT NULL COMMENT 'IMAGE/PDF/TXT',
  file_url VARCHAR(400),
  ocr_text TEXT,
  analysis_json TEXT,
  status VARCHAR(16) NOT NULL DEFAULT 'ANALYZING' COMMENT 'ANALYZING/READY/NEED_TEXT',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_material_course (org_id, course_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_content_pack (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  course_id BIGINT NOT NULL,
  material_id BIGINT,
  unit_name VARCHAR(80),
  title VARCHAR(120) NOT NULL,
  intro VARCHAR(500),
  blocks_json TEXT,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PUBLISHED/OFFLINE',
  published_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_pack_course (org_id, course_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_quiz (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  course_id BIGINT NOT NULL,
  material_id BIGINT,
  unit_name VARCHAR(80),
  type VARCHAR(16) NOT NULL COMMENT 'DICTATION/SENTENCE/QA',
  title VARCHAR(120),
  questions_json TEXT,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PUBLISHED/OFFLINE/ADHOC',
  published_at DATETIME,
  created_by BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_quiz_course (org_id, course_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_checkin (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  checkin_date DATE NOT NULL,
  type VARCHAR(16) NOT NULL COMMENT 'AUDIO/VIDEO/WORD/QUIZ',
  mode VARCHAR(16) COMMENT 'AUDIO/QUIZ',
  quiz_id BIGINT,
  quiz_title VARCHAR(80),
  quiz_json TEXT,
  answers_json TEXT,
  duration_sec INT DEFAULT 0,
  speak_count INT DEFAULT 0,
  score INT,
  error_words VARCHAR(255),
  audio_key VARCHAR(255),
  image_key VARCHAR(255),
  teacher_score INT,
  score_estimated TINYINT NOT NULL DEFAULT 0,
  ai_comment VARCHAR(500),
  comment_status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/CONFIRMED/EDITED',
  teacher_comment VARCHAR(500),
  share_token VARCHAR(40),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_checkin_date (org_id, checkin_date),
  KEY idx_checkin_student (student_id, checkin_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_feedback (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  lesson_id BIGINT,
  feedback_date DATE NOT NULL,
  teacher_id BIGINT,
  raw_note VARCHAR(500),
  draft_short VARCHAR(300),
  draft_long VARCHAR(800),
  evidences VARCHAR(800),
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/CONFIRMED/SENT',
  sent_at DATETIME,
  share_token VARCHAR(40),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_feedback_date (org_id, feedback_date),
  KEY idx_feedback_student (student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_growth_metric (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  term VARCHAR(32) NOT NULL,
  dimension VARCHAR(16) NOT NULL COMMENT 'LISTENING/SPEAKING/READING/CONFIDENCE/HABIT/PHONICS',
  score INT NOT NULL,
  recorded_at DATE NOT NULL,
  KEY idx_growth_student (student_id, recorded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_lesson_plan (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  class_id BIGINT NOT NULL,
  course_id BIGINT,
  course_name VARCHAR(64),
  unit_name VARCHAR(64),
  duration_min INT DEFAULT 60,
  objectives TEXT,
  steps TEXT,
  exercises TEXT,
  weak_points TEXT,
  parent_script VARCHAR(500),
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/CONFIRMED',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_plan_class (class_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_assessment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  assess_date DATE NOT NULL,
  scores VARCHAR(800) NOT NULL,
  total INT,
  level VARCHAR(32),
  ai_review VARCHAR(1000),
  suggestions VARCHAR(1000),
  status VARCHAR(16) NOT NULL DEFAULT 'DONE' COMMENT 'DRAFT/DONE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_assess_student (student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mkt_content (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  title VARCHAR(128) NOT NULL,
  content_type VARCHAR(16) NOT NULL COMMENT 'VIDEO/ARTICLE/SCRIPT',
  platform VARCHAR(32),
  script TEXT,
  status VARCHAR(16) NOT NULL DEFAULT 'QUEUE' COMMENT 'QUEUE/PRODUCING/PUBLISHED',
  publish_date DATE,
  publish_url VARCHAR(300),
  video_url VARCHAR(300),
  cover_url VARCHAR(300),
  views INT DEFAULT 0,
  likes INT DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mkt_clone_video (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  campus_id BIGINT,
  user_id BIGINT,
  title VARCHAR(128) NOT NULL,
  template_code VARCHAR(32) NOT NULL,
  template_name VARCHAR(64),
  script TEXT,
  presenter_name VARCHAR(64),
  photo_url VARCHAR(300) NOT NULL,
  audio_url VARCHAR(300),
  video_url VARCHAR(300),
  cover_url VARCHAR(300),
  duration_seconds INT DEFAULT 0,
  engine VARCHAR(16) DEFAULT 'local' COMMENT 'omni/local',
  provider_task_id VARCHAR(128),
  status VARCHAR(16) DEFAULT 'PENDING' COMMENT 'PENDING/GENERATING/DONE/FAILED',
  error_msg VARCHAR(500),
  created_at DATETIME,
  finished_at DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS crm_renewal (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  risk_level VARCHAR(8) NOT NULL COMMENT 'HIGH/MID/LOW',
  remaining_lessons INT DEFAULT 0,
  days_left INT DEFAULT 0,
  reason VARCHAR(255),
  suggestion VARCHAR(500),
  owner_id BIGINT,
  status VARCHAR(16) NOT NULL DEFAULT 'TODO' COMMENT 'TODO/CONTACTED/DONE',
  due_date DATE,
  done_lessons INT DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_renewal_status (org_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_lesson_hour_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  lesson_id BIGINT,
  type VARCHAR(16) NOT NULL COMMENT 'DEDUCT/GRANT/RENEW/REFUND/ADJUST/REVOKE',
  hours INT NOT NULL COMMENT '正数增加，负数扣减',
  balance_after INT DEFAULT 0,
  package_id BIGINT,
  remark VARCHAR(200),
  operator_id BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_hour_log_student (student_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_order (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  order_no VARCHAR(32) NOT NULL,
  student_id BIGINT NOT NULL,
  course_id BIGINT,
  course_name VARCHAR(64),
  type VARCHAR(16) NOT NULL COMMENT 'ENROLL/RENEW/RETAIL',
  lessons INT DEFAULT 0,
  amount DECIMAL(10,2) DEFAULT 0 COMMENT '应收',
  discount DECIMAL(10,2) DEFAULT 0,
  paid DECIMAL(10,2) DEFAULT 0 COMMENT '实收',
  refunded DECIMAL(10,2) DEFAULT 0 COMMENT '累计已退金额，退费时原子累加',
  pay_method VARCHAR(16) COMMENT 'WECHAT/ALIPAY/CASH/CARD/TRANSFER',
  status VARCHAR(16) NOT NULL DEFAULT 'UNPAID' COMMENT 'UNPAID/PARTIAL/PAID/REFUNDED/CANCELLED',
  sales_id BIGINT,
  remark VARCHAR(200),
  paid_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_order_org (org_id, status, created_at),
  KEY idx_order_student (student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_leave_request (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  lesson_id BIGINT,
  leave_date DATE NOT NULL,
  reason VARCHAR(200),
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED',
  apply_by VARCHAR(16) NOT NULL DEFAULT 'STAFF' COMMENT 'PARENT/STAFF',
  reviewer_id BIGINT,
  reviewed_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_leave_org (org_id, status, leave_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_trial (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  lead_id BIGINT,
  child_name VARCHAR(32),
  phone VARCHAR(32),
  course_id BIGINT,
  course_name VARCHAR(64),
  teacher_id BIGINT,
  room_id BIGINT,
  trial_date DATE,
  start_time VARCHAR(8),
  end_time VARCHAR(8),
  status VARCHAR(16) NOT NULL DEFAULT 'BOOKED' COMMENT 'BOOKED/DONE/CANCELED/CONVERTED',
  feedback VARCHAR(500),
  student_id BIGINT,
  source VARCHAR(24) COMMENT 'AI_KF：企微 AI 发送链接后家长自助预约',
  wecom_external_user_id VARCHAR(64),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_trial_org (org_id, trial_date, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_classroom (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  name VARCHAR(32) NOT NULL,
  capacity INT DEFAULT 0,
  location VARCHAR(64),
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_room_org (org_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_notice (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  type VARCHAR(24) NOT NULL COMMENT 'LESSON_REMIND/LEAVE_RESULT/TRIAL_REMIND/CONFLICT',
  student_id BIGINT,
  lesson_id BIGINT,
  room_id BIGINT,
  title VARCHAR(120),
  content VARCHAR(800),
  channel VARCHAR(16) NOT NULL DEFAULT 'INAPP' COMMENT 'INAPP/WECOM',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SENT',
  sent_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_notice_org (org_id, status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_hour_package (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT NOT NULL,
  course_id BIGINT,
  name VARCHAR(64),
  total_hours INT DEFAULT 0,
  used_hours INT DEFAULT 0,
  expire_date DATE,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/EXHAUSTED/EXPIRED',
  order_id BIGINT,
  remark VARCHAR(200),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_pkg_student (org_id, student_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ai_call_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  user_id BIGINT,
  scene VARCHAR(32) NOT NULL,
  model VARCHAR(64),
  prompt_tokens INT DEFAULT 0,
  completion_tokens INT DEFAULT 0,
  cost DECIMAL(10,4) DEFAULT 0,
  success TINYINT DEFAULT 1,
  error_msg VARCHAR(255),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_ai_log (org_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ai_quota (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  total INT NOT NULL DEFAULT 10000,
  used INT NOT NULL DEFAULT 0,
  reset_date DATE,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_quota_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ai_knowledge_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  category VARCHAR(32) DEFAULT '其他',
  question VARCHAR(120) NOT NULL,
  answer VARCHAR(1000) NOT NULL,
  enabled TINYINT NOT NULL DEFAULT 1,
  hit_count INT NOT NULL DEFAULT 0,
  sort_no INT DEFAULT 100,
  created_by BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_knowledge_org (org_id, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS org_ai_config (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  base_url VARCHAR(200),
  api_key VARCHAR(200),
  model VARCHAR(80),
  temperature DECIMAL(3,2) DEFAULT 0.60,
  max_tokens INT DEFAULT 1200,
  enabled TINYINT NOT NULL DEFAULT 1,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_org_ai (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS wecom_config (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  corp_id VARCHAR(64),
  secret VARCHAR(160),
  app_secret VARCHAR(160),
  open_kf_id VARCHAR(64),
  token VARCHAR(64),
  encoding_aes_key VARCHAR(64),
  agent_id VARCHAR(32),
  callback_url VARCHAR(300),
  sync_cursor VARCHAR(160),
  last_sync_at DATETIME,
  enabled TINYINT NOT NULL DEFAULT 1,
  auto_reply TINYINT NOT NULL DEFAULT 1,
  auto_reply_prompt VARCHAR(1000),
  auto_reply_max INT NOT NULL DEFAULT 15,
  auto_reply_fresh_minutes INT DEFAULT 10,
  welcome_message VARCHAR(500),
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_wecom_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS wecom_kf (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  open_kf_id VARCHAR(64) NOT NULL,
  name VARCHAR(64),
  ai_enabled TINYINT NOT NULL DEFAULT 1,
  ai_prompt VARCHAR(2000),
  ai_max INT,
  ai_scope VARCHAR(200) DEFAULT 'ORG,COURSE',
  campus_id BIGINT,
  sync_cursor VARCHAR(160),
  last_sync_at DATETIME,
  disabled TINYINT DEFAULT 0,
  UNIQUE KEY uk_kf (org_id, open_kf_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS wecom_conversation (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  external_user_id VARCHAR(64) NOT NULL,
  open_kf_id VARCHAR(64),
  nickname VARCHAR(64),
  last_message VARCHAR(500),
  last_message_time DATETIME,
  unread INT NOT NULL DEFAULT 0 COMMENT '旧版机构级未读，已废弃；未读按人从 wecom_conversation_read 实时计算',
  reply_status VARCHAR(16) COMMENT 'PENDING 待回复 / AI_REPLIED AI 已回 / REPLIED 已回复；老会话为 NULL',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_conv_user (org_id, external_user_id),
  KEY idx_conv_time (org_id, last_message_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS wecom_conversation_read (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  external_user_id VARCHAR(64) NOT NULL,
  last_read_message_id BIGINT NOT NULL DEFAULT 0,
  last_read_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME,
  UNIQUE KEY uk_conv_read (org_id, user_id, external_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS wecom_message (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  external_user_id VARCHAR(64) NOT NULL,
  open_kf_id VARCHAR(64),
  direction VARCHAR(8) NOT NULL COMMENT 'IN/OUT',
  msg_type VARCHAR(16) NOT NULL,
  content TEXT,
  msg_id VARCHAR(64),
  auto_reply TINYINT NOT NULL DEFAULT 0,
  send_time DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_wmsg (org_id, external_user_id, id),
  UNIQUE KEY uk_wmsg_org_msg (org_id, msg_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_trial_invite (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  campus_id BIGINT,
  token VARCHAR(64) NOT NULL,
  title VARCHAR(64),
  course_id BIGINT,
  teacher_id BIGINT,
  expire_at DATETIME,
  enabled TINYINT NOT NULL DEFAULT 1,
  used_count INT NOT NULL DEFAULT 0,
  source VARCHAR(24) COMMENT 'AI_KF：企微 AI 自动生成',
  used_limit INT COMMENT '使用次数上限，为空不限制',
  wecom_external_user_id VARCHAR(64),
  owner_id BIGINT,
  created_by BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_invite_token (token),
  KEY idx_invite_org (org_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS wecom_ai_link (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  conversation_id BIGINT,
  external_user_id VARCHAR(64) NOT NULL,
  open_kf_id VARCHAR(64),
  lead_id BIGINT,
  kind VARCHAR(16) NOT NULL DEFAULT 'TRIAL' COMMENT 'TRIAL/SHOP',
  token VARCHAR(64),
  url VARCHAR(500),
  title VARCHAR(120),
  trigger_reason VARCHAR(200),
  intent_score INT,
  status VARCHAR(16) NOT NULL DEFAULT 'SENT' COMMENT 'SENT/CLICKED/BOOKED/FAILED',
  sent_at DATETIME,
  clicked_at DATETIME,
  booked_at DATETIME,
  trial_id BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_ai_link_user (org_id, external_user_id, sent_at),
  KEY idx_ai_link_token (token),
  KEY idx_ai_link_org_day (org_id, sent_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_album_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  campus_id BIGINT,
  class_id BIGINT,
  lesson_id BIGINT,
  student_id BIGINT,
  type VARCHAR(16) NOT NULL DEFAULT 'PHOTO',
  url VARCHAR(500) NOT NULL,
  title VARCHAR(120),
  share_token VARCHAR(64),
  created_by BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_album_org (org_id, created_at),
  KEY idx_album_student (org_id, student_id),
  UNIQUE KEY uk_album_share (share_token)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_survey (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  campus_id BIGINT,
  student_id BIGINT,
  teacher_id BIGINT,
  title VARCHAR(120),
  token VARCHAR(64) NOT NULL,
  score INT,
  comment VARCHAR(1000),
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  submitted_at DATETIME,
  created_by BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_survey_token (token),
  KEY idx_survey_org (org_id, created_at),
  KEY idx_survey_student (org_id, student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS edu_parent_meeting (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  campus_id BIGINT,
  student_id BIGINT,
  class_id BIGINT,
  meeting_date DATE,
  topic VARCHAR(160),
  content TEXT,
  action_items TEXT,
  teacher_id BIGINT,
  created_by BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_meeting_org (org_id, meeting_date),
  KEY idx_meeting_student (org_id, student_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sys_wechat_mp_config (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  app_id VARCHAR(64),
  app_secret VARCHAR(128),
  enabled TINYINT NOT NULL DEFAULT 0,
  lesson_template_id VARCHAR(64),
  feedback_template_id VARCHAR(64),
  survey_template_id VARCHAR(64),
  test_openid VARCHAR(128),
  updated_at DATETIME,
  UNIQUE KEY uk_wechat_mp_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sys_wechat_mp_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  student_id BIGINT,
  openid VARCHAR(128),
  template_id VARCHAR(64),
  title VARCHAR(160),
  content VARCHAR(500),
  status VARCHAR(16) NOT NULL DEFAULT 'SENT',
  error VARCHAR(500),
  created_by BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_wmp_log_org (org_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sys_operation_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT,
  user_id BIGINT,
  user_name VARCHAR(64),
  role VARCHAR(32),
  method VARCHAR(8),
  path VARCHAR(255),
  action VARCHAR(120),
  detail VARCHAR(500),
  ip VARCHAR(64),
  status INT,
  duration_ms BIGINT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_oplog_org (org_id, created_at),
  KEY idx_oplog_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sys_campus (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  org_id BIGINT NOT NULL,
  name VARCHAR(60) NOT NULL,
  address VARCHAR(200),
  phone VARCHAR(30),
  principal_id BIGINT,
  status VARCHAR(16) DEFAULT 'ACTIVE',
  sort_no INT DEFAULT 0,
  created_at DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
