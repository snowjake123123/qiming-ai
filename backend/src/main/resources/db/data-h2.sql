-- 启明AI 演示种子数据（豆豆藤少儿英语 · 城东校区）
-- 所有账号密码均为 123456

INSERT INTO sys_org (id, name) VALUES (1, '豆豆藤少儿英语 · 城东校区');

INSERT INTO sys_user (id, org_id, name, username, password, role, phone, title) VALUES
(1, 1, '陈曦', 'boss', 'pbkdf2$120000$cWltaW5nLXNhbHQtMjAyNg==$QXsVmApXJAfbIsoxru4zQa5M7HbWJGEXz5IU7sh6OFI=', 'BOSS', '13800000001', '校长'),
(2, 1, '王婷', 'sales', 'pbkdf2$120000$cWltaW5nLXNhbHQtMjAyNg==$QXsVmApXJAfbIsoxru4zQa5M7HbWJGEXz5IU7sh6OFI=', 'SALES', '13800000002', '招生顾问'),
(3, 1, '李悦', 'teacher', 'pbkdf2$120000$cWltaW5nLXNhbHQtMjAyNg==$QXsVmApXJAfbIsoxru4zQa5M7HbWJGEXz5IU7sh6OFI=', 'TEACHER', '13800000003', '教学主管'),
(4, 1, '平台管理员', 'admin', 'pbkdf2$120000$cWltaW5nLXNhbHQtMjAyNg==$QXsVmApXJAfbIsoxru4zQa5M7HbWJGEXz5IU7sh6OFI=', 'PLATFORM_ADMIN', '13800000004', '平台管理员');

INSERT INTO edu_course (id, org_id, name, category, subject, level, age_range, total_lessons, description, status, created_at, updated_at) VALUES
(1, 1, '牛津树 Oxford Tree', 'ENGLISH', 'ENGLISH', '进阶', '6-9 岁', 96, '牛津树分级阅读主线课程，结课后自动推送课后测评', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
(2, 1, '自然拼读 Phonics', 'ENGLISH', 'ENGLISH', '启蒙', '4-6 岁', 72, '自然拼读启蒙课程，配套拼读与听说练习', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
(3, 1, 'KET 备考', 'ENGLISH', 'ENGLISH', '冲刺', '8-12 岁', 48, '剑桥 KET 考级冲刺课程', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);

INSERT INTO edu_class (id, org_id, name, teacher_id, course_id, course_name, unit_name, schedule_text, student_count) VALUES
(1, 1, '菁英A班', 3, 1, '牛津树 Oxford Tree', 'Unit 3 一般过去时', '周二、周四 18:30', 6),
(2, 1, '启蒙B班', 3, 2, '自然拼读 Phonics', 'Unit 5 辅音组合', '周一、周三 17:00', 5),
(3, 1, '冲刺C班', 3, 3, 'KET 备考', 'Unit 2 校园话题', '周六 09:00', 5);

INSERT INTO edu_student (id, org_id, name, birthday, gender, class_id, parent_name, parent_phone, status, enroll_end_date, total_lessons, used_lessons, last_study_date, continue_sign_days, rank_level, avatar_color) VALUES
(1, 1, '李朵朵', '2018-03-12', '女', 1, '李女士', '13900000001', 'ACTIVE', DATEADD('DAY', 120, CURRENT_DATE), 96, 72, CURDATE(), 18, '金牌学员', '#C0452F'),
(2, 1, '张一诺', '2017-11-05', '男', 1, '张先生', '13900000002', 'RISK', DATEADD('DAY', 16, CURRENT_DATE), 96, 88, DATEADD('DAY', -6, CURRENT_DATE), 2, '进步之星', '#17524A'),
(3, 1, '王梓萱', '2018-06-21', '女', 1, '王女士', '13900000003', 'ACTIVE', DATEADD('DAY', 90, CURRENT_DATE), 96, 60, CURDATE(), 25, '打卡达人', '#A97417'),
(4, 1, '刘星宇', '2017-09-18', '男', 1, '刘先生', '13900000004', 'RISK', DATEADD('DAY', 9, CURRENT_DATE), 96, 90, DATEADD('DAY', -12, CURRENT_DATE), 0, '待唤醒', '#2E7D5B'),
(5, 1, '陈思远', '2018-01-30', '男', 1, '陈女士', '13900000005', 'ACTIVE', DATEADD('DAY', 150, CURRENT_DATE), 96, 40, CURDATE(), 9, '阅读小达人', '#6B5B95'),
(6, 1, '赵可可', '2018-08-08', '女', 1, '赵女士', '13900000006', 'ACTIVE', DATEADD('DAY', 75, CURRENT_DATE), 96, 55, DATEADD('DAY', -1, CURRENT_DATE), 6, '口语新星', '#B5651D'),
(7, 1, '孙浩然', '2019-02-14', '男', 2, '孙先生', '13900000007', 'ACTIVE', DATEADD('DAY', 100, CURRENT_DATE), 72, 30, CURDATE(), 12, '拼读能手', '#17524A'),
(8, 1, '周语桐', '2019-05-26', '女', 2, '周女士', '13900000008', 'RISK', DATEADD('DAY', 12, CURRENT_DATE), 72, 64, DATEADD('DAY', -8, CURRENT_DATE), 1, '待续费', '#C0452F'),
(9, 1, '吴天佑', '2019-07-19', '男', 2, '吴先生', '13900000009', 'ACTIVE', DATEADD('DAY', 130, CURRENT_DATE), 72, 22, CURDATE(), 15, '进步之星', '#A97417'),
(10, 1, '郑心怡', '2018-12-02', '女', 2, '郑女士', '13900000010', 'ACTIVE', DATEADD('DAY', 60, CURRENT_DATE), 72, 48, DATEADD('DAY', -2, CURRENT_DATE), 4, '拼读能手', '#2E7D5B'),
(11, 1, '黄子睿', '2016-10-09', '男', 3, '黄先生', '13900000011', 'ACTIVE', DATEADD('DAY', 80, CURRENT_DATE), 48, 20, CURDATE(), 7, '备考中', '#6B5B95'),
(12, 1, '林小满', '2017-04-23', '女', 3, '林女士', '13900000012', 'ACTIVE', DATEADD('DAY', 45, CURRENT_DATE), 48, 36, CURDATE(), 11, '备考中', '#B5651D');

INSERT INTO crm_lead (id, org_id, child_name, parent_name, phone, source, stage, intent_level, owner_id, next_follow_date, remark, last_follow_at, created_at) VALUES
(1, 1, '果果', '果果妈妈', '13700000001', 'DOUYIN', 'NEW', 'A', 2, CURDATE(), '抖音私信咨询，孩子 7 岁零基础，住在万达附近', NULL, DATEADD('HOUR', -2, NOW())),
(2, 1, '豆豆', '豆豆爸爸', '13700000002', 'WECHAT', 'CONTACTED', 'B', 2, DATEADD('DAY', 1, CURRENT_DATE), '想对比三家，关注价格与师资', DATEADD('DAY', -1, NOW()), DATEADD('DAY', -2, NOW())),
(3, 1, '安安', '安安妈妈', '13700000003', 'REFERRAL', 'BOOKED', 'A', 2, CURDATE(), '老生转介绍，已约周三 17:00 试听', DATEADD('HOUR', -4, NOW()), DATEADD('DAY', -1, NOW())),
(4, 1, '乐乐', '乐乐妈妈', '13700000004', 'MEITUAN', 'ARRIVED', 'B', 2, CURDATE(), '到店体验过环境，孩子在读一年级', DATEADD('HOUR', -6, NOW()), DATEADD('DAY', -3, NOW())),
(5, 1, '小北', '小北爸爸', '13700000005', 'WALKIN', 'TRIAL', 'A', 2, DATEADD('DAY', 2, CURRENT_DATE), '试听反馈很好，等家长算预算', DATEADD('DAY', -2, NOW()), DATEADD('DAY', -5, NOW())),
(6, 1, '米粒', '米粒妈妈', '13700000006', 'DOUYIN', 'NEW', 'C', 2, DATEADD('DAY', 3, CURRENT_DATE), '只问了暑期班，可能在比价', NULL, DATEADD('HOUR', -5, NOW())),
(7, 1, '天天', '天天爸爸', '13700000007', 'WECHAT', 'SIGNED', 'A', 2, NULL, '已报名 96 课时，本周开课', DATEADD('DAY', -6, NOW()), DATEADD('DAY', -9, NOW())),
(8, 1, '悦悦', '悦悦妈妈', '13700000008', 'REFERRAL', 'CONTACTED', 'B', 2, DATEADD('DAY', 1, CURRENT_DATE), '朋友推荐，孩子在别家学过一年', DATEADD('DAY', -3, NOW()), DATEADD('DAY', -7, NOW())),
(9, 1, '小宇', '小宇妈妈', '13700000009', 'MEITUAN', 'LOST', 'D', 2, NULL, '选择了更近的机构', DATEADD('DAY', -15, NOW()), DATEADD('DAY', -20, NOW())),
(10, 1, '糖糖', '糖糖爸爸', '13700000010', 'DOUYIN', 'NEW', 'B', 2, CURDATE(), '晚上 9 点私信，问有没有试听位', NULL, DATEADD('HOUR', -1, NOW()));

INSERT INTO crm_call_log (id, org_id, lead_id, user_id, call_at, result, next_follow, remark_raw, objection, intent_level, ai_next_action, filled_at, created_at) VALUES
(1, 1, 2, 2, DATEADD('DAY', -1, NOW()), 'connected_no_intent', DATEADD('DAY', 1, CURRENT_DATE), '妈妈说价格有点贵，想再看看', '价格', 'B', '下次回访可提分期或赠送 4 课时', DATEADD('DAY', -1, NOW()), DATEADD('DAY', -1, NOW())),
(2, 1, 3, 2, DATEADD('HOUR', -4, NOW()), 'wechat_added', CURDATE(), '已加微信，约周三试听', '无', 'A', '试听前一天发确认消息', DATEADD('HOUR', -4, NOW()), DATEADD('HOUR', -4, NOW())),
(3, 1, 4, 2, DATEADD('DAY', -2, NOW()), 'connected_intent', CURDATE(), '孩子喜欢课堂，家长问课时怎么算', '价格', 'B', '发送课时价格表与老生转介绍政策', DATEADD('DAY', -2, NOW()), DATEADD('DAY', -2, NOW())),
(4, 1, 5, 2, DATEADD('DAY', -2, NOW()), 'connected_intent', DATEADD('DAY', 2, CURRENT_DATE), '试听很满意，说和爸爸商量一下', '家人意见', 'A', '约定 2 天后回访，可邀请爸爸一起到店', DATEADD('DAY', -2, NOW()), DATEADD('DAY', -2, NOW())),
(5, 1, 8, 2, DATEADD('DAY', -3, NOW()), 'no_answer', DATEADD('DAY', 1, CURRENT_DATE), '', NULL, NULL, NULL, DATEADD('DAY', -3, NOW()), DATEADD('DAY', -3, NOW()));

INSERT INTO edu_lesson (id, org_id, class_id, course_name, unit_name, lesson_date, start_time, end_time, teacher_id, status) VALUES
(1, 1, 1, '牛津树 Oxford Tree', 'Unit 3 一般过去时', CURDATE(), '18:30', '20:00', 3, 'PLANNED'),
(2, 1, 2, '自然拼读 Phonics', 'Unit 5 辅音组合', CURDATE(), '17:00', '18:00', 3, 'PLANNED'),
(3, 1, 3, 'KET 备考', 'Unit 2 校园话题', DATEADD('DAY', 1, CURRENT_DATE), '09:00', '10:30', 3, 'PLANNED'),
(4, 1, 1, '牛津树 Oxford Tree', 'Unit 2 现在进行时', DATEADD('DAY', -1, CURRENT_DATE), '18:30', '20:00', 3, 'FINISHED'),
(5, 1, 2, '自然拼读 Phonics', 'Unit 4 短元音复习', DATEADD('DAY', -1, CURRENT_DATE), '17:00', '18:00', 3, 'FINISHED');

INSERT INTO edu_attendance (lesson_id, student_id, status, checked_at) VALUES
(4, 1, 'PRESENT', DATEADD('DAY', -1, NOW())),
(4, 2, 'ABSENT', DATEADD('DAY', -1, NOW())),
(4, 3, 'PRESENT', DATEADD('DAY', -1, NOW())),
(4, 4, 'LEAVE', DATEADD('DAY', -1, NOW())),
(4, 5, 'PRESENT', DATEADD('DAY', -1, NOW())),
(4, 6, 'PRESENT', DATEADD('DAY', -1, NOW())),
(5, 7, 'PRESENT', DATEADD('DAY', -1, NOW())),
(5, 8, 'ABSENT', DATEADD('DAY', -1, NOW())),
(5, 9, 'PRESENT', DATEADD('DAY', -1, NOW())),
(5, 10, 'PRESENT', DATEADD('DAY', -1, NOW()));

INSERT INTO edu_checkin (id, org_id, student_id, checkin_date, type, duration_sec, speak_count, score, error_words, audio_key, ai_comment, comment_status, created_at) VALUES
(1, 1, 1, CURDATE(), 'AUDIO', 380, 14, 86, 'thirty, three', 'demo/duoduo.mp3', '朵朵今天跟读 14 句、开口 14 次，比上周更连贯。thirty 和 three 的 th 音还是容易漏气，建议对着镜子练 3 遍舌尖位置。', 'PENDING', DATEADD('HOUR', -3, NOW())),
(2, 1, 3, CURDATE(), 'AUDIO', 300, 11, 91, 'think', 'demo/zixuan.mp3', '梓萱连续 25 天打卡，句子语调自然，think 的咬舌音已经明显改善。可以把语速再提高一点点，挑战跟读原音 1.2 倍速。', 'CONFIRMED', DATEADD('HOUR', -4, NOW())),
(3, 1, 5, CURDATE(), 'VIDEO', 420, 9, 78, 'there, their', 'demo/siyuan.mp4', '思远今天读了 9 句，时长 7 分钟。there 和 their 读音混淆，建议用一句话对比记忆：There is their book. 明天重点复听这两句。', 'PENDING', DATEADD('HOUR', -5, NOW())),
(4, 1, 6, DATEADD('DAY', -1, CURRENT_DATE), 'AUDIO', 260, 12, 88, 'colour', 'demo/keke.mp3', '可可的 colour 发音已经纠正到位，连读比上周顺。保持每天 5 分钟，下周尝试整段复述。', 'CONFIRMED', DATEADD('DAY', -1, NOW())),
(5, 1, 2, DATEADD('DAY', -6, CURRENT_DATE), 'AUDIO', 120, 4, 61, 'this, that', 'demo/yinuo.mp3', '一诺本周只打卡 1 次，开口 4 次，this/that 的 th 音不稳定。建议家长固定晚饭后 5 分钟，从 3 句开始。', 'CONFIRMED', DATEADD('DAY', -6, NOW())),
(6, 1, 7, CURDATE(), 'WORD', 180, 20, 84, 'ship, sheep', 'demo/haoran.mp3', '浩然单词练习 20 次，ship/sheep 长短音还要再区分，建议配合手势：短音快收、长音拖长。', 'PENDING', DATEADD('HOUR', -2, NOW())),
(7, 1, 9, CURDATE(), 'AUDIO', 330, 13, 89, 'weather', 'demo/tianyou.mp3', '天佑今天读了 13 句，weather 的 th 已经能咬舌，进步明显。明天可以尝试独立朗读整段绘本。', 'PENDING', DATEADD('HOUR', -1, NOW()));

INSERT INTO edu_feedback (id, org_id, student_id, lesson_id, feedback_date, teacher_id, raw_note, draft_short, draft_long, evidences, status, sent_at, created_at) VALUES
(1, 1, 1, 4, DATEADD('DAY', -1, CURRENT_DATE), 3, '今天状态好，过去时句型掌握不错，thirty 发音还要练', '朵朵今天过去时句型用得又快又准，跟读 14 句只错了 thirty、three 两个词，建议睡前再练 3 遍 th 音。', '朵朵今天课堂状态很好，一般过去时句型能独立造句，跟读 14 句、开口 14 次。薄弱点集中在 thirty / three 的 th 音，已经带她练了舌尖位置。建议今晚睡前对着镜子再练 3 遍，明天课上我会重点复听。', '["跟读14句","错词：thirty, three","课堂造句 6 句"]', 'SENT', DATEADD('HOUR', -20, NOW()), DATEADD('HOUR', -22, NOW())),
(2, 1, 3, 4, DATEADD('DAY', -1, CURRENT_DATE), 3, '梓萱很稳，语调自然，可以提速', '梓萱今天语调自然、连读顺畅，think 的咬舌音已经改到位，下一步可以把跟读速度提到 1.2 倍。', '梓萱今天表现很稳，整段跟读语调自然，think 的咬舌音已经完全改到位。连续 25 天打卡让她对句子节奏很敏感。下一步建议把跟读速度提到 1.2 倍，挑战更长的段落。', '["跟读11句","评测91分","连续打卡25天"]', 'CONFIRMED', NULL, DATEADD('HOUR', -21, NOW())),
(3, 1, 5, 4, DATEADD('DAY', -1, CURRENT_DATE), 3, '思远 there/their 还是混，注意力后半段有点散', '思远今天读了 9 句，there 和 their 还是容易混，建议用 There is their book 这句对比记忆。', '思远今天跟读 9 句、时长 7 分钟，前半段专注度很好，后半段稍有分散。there / their 的读音仍然混淆，我已经用 There is their book. 做了对比示范。建议家长明天陪他复听这两句，各读 5 遍。', '["跟读9句","错词：there, their","时长7分钟"]', 'DRAFT', NULL, DATEADD('HOUR', -19, NOW()));

INSERT INTO edu_assessment (id, org_id, student_id, assess_date, scores, total, level, ai_review, suggestions, status) VALUES
(1, 1, 1, DATEADD('DAY', -7, CURRENT_DATE), '{"listening":82,"speaking":86,"reading":74,"phonics":79,"confidence":88,"habit":92}', 84, '启蒙进阶 · 表达型', '朵朵的听说优势明显，开口意愿强、连续打卡 18 天，语感在同龄段属于前列。相对薄弱的是阅读解码，遇到多音节词会停顿。', '["每天 10 分钟分级阅读，从 AA 级开始","th 音专项练习，每天 3 遍","保持打卡，月底挑战整段复述"]', 'DONE'),
(2, 1, 2, DATEADD('DAY', -7, CURRENT_DATE), '{"listening":68,"speaking":61,"reading":58,"phonics":64,"confidence":55,"habit":42}', 60, '基础巩固 · 待唤醒', '一诺听力理解尚可，但开口次数偏少、打卡中断明显，发音稳定性不足。近两周缺勤 1 次、打卡仅 1 次。', '["固定晚饭后 5 分钟打卡","从 3 句短句开始，降低门槛","本周电话沟通一次，了解家庭练习环境"]', 'DONE'),
(3, 1, 7, DATEADD('DAY', -5, CURRENT_DATE), '{"listening":76,"speaking":72,"reading":81,"phonics":85,"confidence":70,"habit":78}', 77, '拼读优势 · 稳步上升', '浩然拼读规则掌握扎实，ship/sheep 长短音仍需区分，句子层面的连贯性有提升空间。', '["长短音手势法练习，每天 5 组","尝试整句跟读，注意连读","周末录一段 30 秒自我介绍"]', 'DONE');

INSERT INTO edu_lesson_plan (id, org_id, class_id, unit_name, duration_min, objectives, steps, exercises, weak_points, parent_script, status, created_at) VALUES
(1, 1, 1, 'Unit 3 一般过去时', 90,
 '["能用 8 个不规则动词复述上周末发生的事","能在对话中正确使用 did 提问","能听懂并跟读 Unit 3 绘本"]',
 '["热身 10 分钟：动作猜词，引出 went / saw / ate","输入 20 分钟：绘本精读 + 时间线板书","操练 25 分钟：两人一组问答 Did you...?","输出 20 分钟：我的周末三句话","总结 15 分钟：错词回顾 + 打卡任务布置"]',
 '["填空：Yesterday I ___ (go) to the park.","连线：不规则动词原形与过去式","口语：和同伴互问上周末做了什么"]',
 '["thirty / three 的 th 音","there / their 混淆","did 后动词误用过去式"]',
 '今天带孩子练了过去时造句，回家可以问问他周末做了什么，用三句话回答即可。', 'CONFIRMED', DATEADD('DAY', -2, NOW()));

INSERT INTO mkt_content (id, org_id, title, content_type, platform, script, status, publish_date, views, likes) VALUES
(1, 1, '孩子背单词总记不住？试试这三个动作', 'VIDEO', '抖音', '【开场】你家孩子是不是今天背、明天忘？\n【痛点】不是孩子不努力，是方法只用了一半。\n【方法一】读出来，让耳朵参与记忆。\n【方法二】放到句子里，单词才有钩子。\n【方法三】第二天回看，只花 3 分钟。\n【结尾】评论区回复"打卡"，领一份 7 天启蒙清单。', 'PUBLISHED', DATEADD('DAY', -3, CURRENT_DATE), 12800, 436),
(2, 1, '7 岁零基础，三个月能到什么程度', 'VIDEO', '视频号', '【开场】7 岁零基础，三个月能到什么程度？\n【展示】这是我们校区朵朵的真实记录。\n【对比】第一周只能跟读 3 句，第十二周能复述整段绘本。\n【关键】每天 5 分钟，家长陪着打卡。\n【结尾】想看同龄孩子的成长档案，私信"档案"。', 'PUBLISHED', DATEADD('DAY', -1, CURRENT_DATE), 5600, 218),
(3, 1, '秋季班最后的试听位', 'SCRIPT', '朋友圈', '【教师节后第一波】秋季班只剩 6 个试听位。\n【利益点】到店即送一次发音测评 + 成长方案。\n【稀缺】本周三、周六各 3 个名额。\n【行动】回复"试听"锁定时间。', 'PRODUCING', NULL, 0, 0),
(4, 1, '为什么我们不承诺提分', 'ARTICLE', '公众号', '【观点】教育不是快递，没有承诺时效。\n【解释】我们能承诺的是每天被看见、每周有反馈。\n【证据】每节课后有 AI 点评，老师确认后发给家长。\n【结尾】想看看反馈长什么样，文末预约。', 'QUEUE', NULL, 0, 0);

INSERT INTO crm_renewal (id, org_id, student_id, risk_level, remaining_lessons, days_left, reason, suggestion, owner_id, status, due_date) VALUES
(1, 1, 4, 'HIGH', 6, 9, '连续 12 天未打卡，近两周缺勤 1 次，家长未回复消息', '先由老师发一次学习回顾，再由顾问电话沟通续费方案，优先提"老生续费赠 4 课时"', 2, 'TODO', DATEADD('DAY', 3, CURRENT_DATE)),
(2, 1, 2, 'HIGH', 8, 16, '打卡中断 6 天，家长上次通话提到价格顾虑', '结合诊断报告讲清学习路径，提供分期方案，避免直接降价', 2, 'CONTACTED', DATEADD('DAY', 2, CURRENT_DATE)),
(3, 1, 8, 'MID', 8, 12, '上课出勤正常但打卡频次下降，家长在比较其他机构', '发送本月成长对比图，邀请参加一次公开课', 2, 'TODO', DATEADD('DAY', 5, CURRENT_DATE)),
(4, 1, 10, 'MID', 24, 60, '剩余课时较多，暂无明确风险信号', '保持每周反馈，期中做一次阶段测评', 2, 'TODO', DATEADD('DAY', 20, CURRENT_DATE)),
(5, 1, 12, 'LOW', 12, 45, '备考进度正常，家长关注考试结果', '考试后安排一次一对一学习规划', 2, 'DONE', DATEADD('DAY', 30, CURRENT_DATE));

INSERT INTO ai_quota (id, org_id, total, used, reset_date) VALUES (1, 1, 10000, 326, DATEADD('DAY', 30, CURRENT_DATE));

-- 成长档案：近 6 周 × 6 维度，按周递增
INSERT INTO edu_growth_metric (org_id, student_id, term, dimension, score, recorded_at)
SELECT 1, s.id, '2026 秋季学期', d.dim,
       58 + w.n * 4 + ((s.id * 3 + d.ord * 2) % 9),
       DATEADD('DAY', -(35 - w.n * 7), CURRENT_DATE)
FROM edu_student s
JOIN (SELECT 'LISTENING' AS dim, 1 AS ord UNION ALL SELECT 'SPEAKING', 2 UNION ALL SELECT 'READING', 3
      UNION ALL SELECT 'CONFIDENCE', 4 UNION ALL SELECT 'HABIT', 5 UNION ALL SELECT 'PHONICS', 6) d
JOIN (SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5) w
WHERE s.id <= 8;

-- 机构知识库（FAQ）：企微 AI 自动回复会引用启用中的问答
INSERT INTO ai_knowledge_item (id, org_id, category, question, answer, enabled, hit_count, sort_no, created_at, updated_at) VALUES
(1, 1, '试听', '可以先试听吗？', '可以，本周还有免费试听位。方便的话告诉我孩子年龄、之前学过英语吗、哪天有空，我帮您约最合适的班。试听 40 分钟，含发音测评和一份学习建议。', 1, 0, 100, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
(2, 1, '价格', '学费怎么收？', '费用跟班型和课时包有关，不同基础适合的班不一样。建议先带孩子做一次免费试听和测评，我根据测评结果给您一份具体方案和费用，不在线随口报价。', 1, 0, 100, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
(3, 1, '课程', '你们用什么教材？', '低龄用自然拼读 Phonics 打底，进阶用牛津树 Oxford Tree 分级阅读，备考阶段用 KET 专项。每个单元配打卡纠音和课后测验，家长能直接看到进步。', 1, 0, 100, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
(4, 1, '师资', '老师是外教还是中教？', '中教为主、外教配合。中教负责发音纠正和习惯养成，外教负责口语输出和真实场景对话，老师都有少儿英语教学经验并持证上岗。', 1, 0, 100, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
(5, 1, '地址', '校区在哪里？停车方便吗？', '我们在城东校区，周边停车方便。您方便的话我发个定位给您，到店前告诉我一声，我提前跟前台说好接待。', 1, 0, 100, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
(6, 1, '退费', '中途不想学了能退费吗？', '可以的，按合同约定的剩余课时办理。您先别着急，具体情况我请校区负责人跟您对接，把剩余课时和流程一次说清楚。', 1, 0, 100, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);

-- 企微会话演示数据：用于 AI 质检、风险词与话术推荐
INSERT INTO wecom_conversation (org_id, external_user_id, open_kf_id, nickname, last_message, last_message_time, unread, created_at) VALUES
(1, 'wm_demo_mother', 'kf_demo_1', '朵朵妈妈', '你们学费能不能便宜点，别家比你们便宜', DATEADD('MINUTE', -35, CURRENT_TIMESTAMP), 1, CURRENT_TIMESTAMP),
(1, 'wm_demo_father', 'kf_demo_1', '一诺爸爸', '效果不明显，太贵了，我想退费', DATEADD('HOUR', -5, CURRENT_TIMESTAMP), 2, CURRENT_TIMESTAMP),
(1, 'wm_demo_new', 'kf_demo_1', '新家长-试听咨询', '孩子 6 岁，想先试听，周六有空吗？', DATEADD('MINUTE', -8, CURRENT_TIMESTAMP), 1, CURRENT_TIMESTAMP),
(1, 'wm_demo_angry', 'kf_demo_1', '子睿爸爸', '你们再不给处理我就投诉，找律师', DATEADD('MINUTE', -12, CURRENT_TIMESTAMP), 3, CURRENT_TIMESTAMP);

INSERT INTO wecom_message (org_id, external_user_id, open_kf_id, direction, msg_type, content, msg_id, auto_reply, send_time, created_at) VALUES
(1, 'wm_demo_mother', 'kf_demo_1', 'IN', 'text', '老师您好，孩子回家说挺喜欢的，想了解一下学费', 'demo-msg-1', 0, DATEADD('MINUTE', -180, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_mother', 'kf_demo_1', 'OUT', 'text', '您好朵朵妈妈，我们按课时包收费，孩子现在的基础适合菁英A班，我先发您一份学习安排，费用我一起说明。', 'demo-msg-2', 1, DATEADD('MINUTE', -170, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_mother', 'kf_demo_1', 'IN', 'text', '你们学费能不能便宜点，别家比你们便宜', 'demo-msg-3', 0, DATEADD('MINUTE', -35, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_father', 'kf_demo_1', 'IN', 'text', '孩子学了一个月，感觉效果不明显', 'demo-msg-4', 0, DATEADD('HOUR', -8, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_father', 'kf_demo_1', 'OUT', 'text', '一诺爸爸，孩子这周的发音准确率从 72% 提到了 86%，我把测评对比发您看看，我们也可以约一次 10 分钟复盘。', 'demo-msg-5', 1, DATEADD('HOUR', -7, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_father', 'kf_demo_1', 'IN', 'text', '效果不明显，太贵了，我想退费', 'demo-msg-6', 0, DATEADD('HOUR', -5, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_new', 'kf_demo_1', 'IN', 'text', '孩子 6 岁，想先试听，周六有空吗？', 'demo-msg-7', 0, DATEADD('MINUTE', -8, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_angry', 'kf_demo_1', 'IN', 'text', '孩子上课两周了，问题一直没人处理', 'demo-msg-8', 0, DATEADD('MINUTE', -40, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP),
(1, 'wm_demo_angry', 'kf_demo_1', 'IN', 'text', '你们再不给处理我就投诉，找律师', 'demo-msg-9', 0, DATEADD('MINUTE', -12, CURRENT_TIMESTAMP), CURRENT_TIMESTAMP);
