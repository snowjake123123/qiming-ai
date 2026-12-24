package com.qiming.ai.common;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.PermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 角色数据权限：校长/平台管理员看全企业，老师只看自己带的班级，销售只看自己的线索
 */
@Service
@RequiredArgsConstructor
public class ScopeService {

    private final EduClassMapper classMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final LeadMapper leadMapper;
    private final WecomConversationMapper conversationMapper;
    private final ActionPermissionService actionPermissionService;
    private final PermissionService permissionService;

    private static final List<String> BUILTIN_ROLES = List.of(
            "BOSS", "SALES", "TEACHER", "FINANCE", "PARENT", "PLATFORM_ADMIN");

    /** 通过「角色与权限」新增的自定义角色，不是账号枚举里的内置角色 */
    public boolean isCustomRole() {
        String current = role();
        return current != null && !current.isBlank() && !BUILTIN_ROLES.contains(current);
    }

    /** 当前自定义角色是否勾选了某个菜单（菜单权限唯一事实源） */
    public boolean hasMenu(String path) {
        return permissionService.hasMenu(UserContext.orgId(), role(), path);
    }

    public String role() {
        return UserContext.get().role();
    }

    public boolean isPlatformAdmin() {
        return "PLATFORM_ADMIN".equals(role());
    }

    public boolean isBoss() {
        return "BOSS".equals(role());
    }

    public boolean isSales() {
        return "SALES".equals(role());
    }

    public boolean isTeacher() {
        return "TEACHER".equals(role());
    }

    public boolean isParent() {
        return "PARENT".equals(role());
    }

    public boolean isFinance() {
        return "FINANCE".equals(role());
    }

    /** 报表数据范围三档：本人 / 本校区 / 全机构 */
    public enum ReportScope {
        SELF("本人"), CAMPUS("本校区"), ORG("全机构");

        private final String label;

        ReportScope(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public static final String ACTION_REPORT_VIEW_ALL = "report.viewAll";
    public static final String ACTION_REPORT_EXPORT = "report.export";

    /** 报表查看：校长、平台管理员，或角色菜单里勾选了教务报表（内置财务默认预置已包含） */
    public boolean canViewReport() {
        return isBoss() || isPlatformAdmin() || hasMenu("/pc/reports");
    }

    public void requireReportView() {
        if (!canViewReport()) {
            throw new BizException(4031, "你没有「查看报表」的操作权限，请联系校长在「权限设置」中开通");
        }
    }

    public boolean canViewAllReports() {
        return actionPermissionService.allowed(UserContext.orgId(), role(), ACTION_REPORT_VIEW_ALL);
    }

    /**
     * 报表可见范围：销售、老师、家长只按本人范围，其余角色由「跨校区看数」决定本校区或全机构。
     * 与 {@link #campusFilter()} 的区别：后者是登录校区上下文，本方法额外叠加 report.viewAll 语义。
     */
    public ReportScope reportScope() {
        if (isSales() || isTeacher() || isParent()) {
            return ReportScope.SELF;
        }
        if (isCustomRole()) {
            return ReportScope.CAMPUS;
        }
        return canViewAllReports() ? ReportScope.ORG : ReportScope.CAMPUS;
    }

    /** 当前账号自己的校区：优先登录时锁定的校区，其次员工档案上的校区 */
    public Long ownCampusId() {
        Long locked = CampusContext.get();
        if (locked != null) {
            return locked;
        }
        SysUser user = userMapper.selectById(UserContext.userId());
        return user == null ? null : user.getCampusId();
    }

    /**
     * 报表与导出统一的校区过滤：返回 null 表示全机构。
     * <ul>
     *   <li>全机构：未切换校区时按请求指定校区（null = 全部），切换后只认当前校区</li>
     *   <li>本校区 / 本人：只能取本人校区，请求其他校区直接 4032（不伪装成没数据）</li>
     * </ul>
     */
    public Long reportCampusFilter(Long requestedCampusId) {
        if (reportScope() == ReportScope.ORG) {
            // 只有校长 / 平台管理员的「切换校区」需要继续收窄；财务等角色的校区锁定是日常业务页的
            // 范围，开通「跨校区看数」后报表与导出按全机构统计，两者口径分开
            Long locked = isBoss() || isPlatformAdmin() ? CampusContext.get() : null;
            if (locked == null) {
                return requestedCampusId;
            }
            if (requestedCampusId != null && !Objects.equals(requestedCampusId, locked)) {
                throw new BizException(4032, "当前已切换到指定校区，不能查看其他校区的数据；如需全机构请先切回全部校区");
            }
            return locked;
        }
        Long own = ownCampusId();
        if (own == null) {
            throw new BizException(4032, "当前账号未绑定校区，只能查看本人数据；请联系校长分配校区或开通「跨校区看数」");
        }
        if (requestedCampusId != null && !Objects.equals(requestedCampusId, own)) {
            throw new BizException(4032, "只能查看本校区数据；如需跨校区看数，请先开通「跨校区看数」");
        }
        return own;
    }

    /** 报表、导出统一的学员范围：null 表示不限，本人范围（销售等）按经营可见学员收窄 */
    public List<Long> reportVisibleStudentIds() {
        return reportScope() == ReportScope.SELF ? businessVisibleStudentIds() : null;
    }

    /**
     * 企微会话：校长、平台管理员，或角色菜单里勾选了企微会话 / 客服账号
     */
    public boolean canSeeWecom() {
        return isBoss() || isPlatformAdmin()
                || hasMenu("/pc/wecom") || hasMenu("/pc/wecom-accounts");
    }

    /**
     * 企微对接配置、客服账号与转接仅校长 / 平台管理员可维护
     */
    public boolean canManageWecom() {
        return isBoss() || isPlatformAdmin();
    }

    public void requireWecom() {
        if (!canSeeWecom()) {
            throw new BizException(403, "仅校长、招生顾问、老师或平台管理员可查看微信客服会话");
        }
    }

    public void requireNotTeacher() {
        if (isTeacher()) {
            throw new BizException(403, "老师账号无权访问线索池");
        }
    }

    /**
     * 销售只能看自己负责的线索，其他角色不限
     */
    public Long leadOwnerFilter() {
        return isSales() ? UserContext.userId() : null;
    }

    /**
     * 可见的企微客户：招生顾问看自己负责的线索 / 学员对应客户，老师看自己带班学员家长，
     * 再加上还没有关联线索 / 学员的客户以及分配给我、待认领的会话，否则新进的家长消息谁都看不到。
     * 返回 null 表示不限（校长、平台管理员）。
     * 企微会话列表、AI 质检列表 / 统计 / 批量质检都用这一套口径。
     */
    public Set<String> visibleWecomExternalUserIds() {
        if (!isSales() && !isTeacher()) {
            return null;
        }
        Set<String> visible = new LinkedHashSet<>();
        if (isSales()) {
            leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                            .eq(Lead::getOrgId, UserContext.orgId())
                            .eq(Lead::getDeleted, 0)
                            .eq(Lead::getOwnerId, UserContext.userId())
                            .isNotNull(Lead::getExternalUserId)
                            .ne(Lead::getExternalUserId, ""))
                    .forEach(lead -> visible.add(lead.getExternalUserId()));
            studentMapper.selectList(new LambdaQueryWrapper<Student>()
                            .eq(Student::getOrgId, UserContext.orgId())
                            .eq(Student::getOwnerId, UserContext.userId())
                            .isNotNull(Student::getWecomExternalUserId)
                            .ne(Student::getWecomExternalUserId, ""))
                    .forEach(student -> visible.add(student.getWecomExternalUserId()));
        } else {
            // 老师：自己带班学员的家长，保证默认坐席选老师时能看到对应会话
            List<Long> myStudents = visibleStudentIds();
            if (myStudents != null && !myStudents.isEmpty()) {
                studentMapper.selectList(new LambdaQueryWrapper<Student>()
                                .eq(Student::getOrgId, UserContext.orgId())
                                .in(Student::getId, myStudents)
                                .isNotNull(Student::getWecomExternalUserId)
                                .ne(Student::getWecomExternalUserId, ""))
                        .forEach(student -> visible.add(student.getWecomExternalUserId()));
            }
        }
        Set<String> bound = new LinkedHashSet<>();
        leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, UserContext.orgId())
                        .eq(Lead::getDeleted, 0)
                        .isNotNull(Lead::getExternalUserId)
                        .ne(Lead::getExternalUserId, ""))
                .forEach(lead -> bound.add(lead.getExternalUserId()));
        studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .isNotNull(Student::getWecomExternalUserId)
                        .ne(Student::getWecomExternalUserId, ""))
                .forEach(student -> bound.add(student.getWecomExternalUserId()));
        Long me = UserContext.userId();
        conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, UserContext.orgId())
                        .isNotNull(WecomConversation::getExternalUserId)
                        .ne(WecomConversation::getExternalUserId, ""))
                .forEach(conversation -> {
                    // 独立版平台内转人工：分配给我或待认领的会话，即使线索归属他人也要让坐席看到
                    boolean mine = me != null && me.equals(conversation.getAssignedAgentId());
                    boolean queued = "QUEUED".equals(conversation.getHandoffStatus());
                    if (!bound.contains(conversation.getExternalUserId()) || mine || queued) {
                        visible.add(conversation.getExternalUserId());
                    }
                });
        return visible;
    }

    /**
     * 当前生效校区；返回 null 表示不限校区（校长 / 平台管理员未切换校区时）。
     * 老师只看自己带的班级与学员、家长只看自己孩子，范围已经比校区更窄，
     * 再叠加校区过滤会出现「跨校区的班级看不到」「孩子换了校区家长看不到」，
     * 所以这两类角色不再按校区收窄。
     */
    public Long campusFilter() {
        if (isTeacher() || isParent()) {
            return null;
        }
        return CampusContext.get();
    }

    /**
     * 老师可见的班级；返回 null 表示不限
     */
    public List<Long> visibleClassIds() {
        if (!isTeacher()) {
            return null;
        }
        return classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())
                        .eq(EduClass::getTeacherId, UserContext.userId()))
                .stream().map(EduClass::getId).toList();
    }

    /**
     * 老师可见的学员；返回 null 表示不限。
     * 切换校区后返回的是「角色范围 ∩ 当前校区」的学员，订单、续费、请假、打卡、提醒都据此过滤，
     * 保证标签上的数字和列表数据用的是同一套口径。
     */
    public List<Long> visibleStudentIds() {
        List<Long> roleScoped = roleVisibleStudentIds();
        Long campus = campusFilter();
        if (campus == null) {
            return roleScoped;
        }
        Set<Long> campusScoped = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .eq(Student::getCampusId, campus))
                .stream().map(Student::getId).collect(Collectors.toSet());
        if (roleScoped == null) {
            return new ArrayList<>(campusScoped);
        }
        return roleScoped.stream().filter(campusScoped::contains).toList();
    }

    /**
     * 经营数据（收费单、退费台账、学员档案）的可见学员范围，返回 null 表示不限：
     * 校长 / 平台管理员看全机构（受校区切换影响），老师看自己带的学员，
     * 招生顾问只看自己负责的学员（名下负责 + 自己线索转化来的学员），避免顾问看到全机构学员与营收。
     * 学员列表、收费与退费都用这一套口径。
     */
    public List<Long> businessVisibleStudentIds() {
        if (!isSales()) {
            return visibleStudentIds();
        }
        Long campus = campusFilter();
        Set<Long> ids = new LinkedHashSet<>();
        LambdaQueryWrapper<Student> ownerQuery = new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, UserContext.orgId())
                .eq(Student::getOwnerId, UserContext.userId());
        if (campus != null) {
            ownerQuery.eq(Student::getCampusId, campus);
        }
        studentMapper.selectList(ownerQuery).forEach(s -> ids.add(s.getId()));

        LambdaQueryWrapper<Lead> leadQuery = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getOwnerId, UserContext.userId())
                .isNotNull(Lead::getStudentId);
        if (campus != null) {
            leadQuery.eq(Lead::getCampusId, campus);
        }
        List<Long> converted = leadMapper.selectList(leadQuery).stream()
                .map(Lead::getStudentId).distinct().toList();
        if (!converted.isEmpty()) {
            LambdaQueryWrapper<Student> convertedQuery = new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, UserContext.orgId())
                    .in(Student::getId, converted);
            if (campus != null) {
                convertedQuery.eq(Student::getCampusId, campus);
            }
            studentMapper.selectList(convertedQuery).forEach(s -> ids.add(s.getId()));
        }
        return new ArrayList<>(ids);
    }

    private List<Long> roleVisibleStudentIds() {
        if (isParent()) {
            SysUser user = userMapper.selectById(UserContext.userId());
            return user == null || user.getStudentId() == null ? List.of() : List.of(user.getStudentId());
        }
        if (!isTeacher()) {
            return null;
        }
        // 统一口径：老师只看自己带的班级里的学员。
        // 未分班学员、班级已被删除的学员由校长 / 顾问在学员档案里分班后再对老师可见，
        // 避免「试听转化完没分班，老师看到一堆不属于任何班的学员」；班级不存在的脏数据也一并不再对老师可见。
        Set<Long> ids = new LinkedHashSet<>();
        List<Long> classIds = visibleClassIds();
        if (classIds != null && !classIds.isEmpty()) {
            studentMapper.selectList(new LambdaQueryWrapper<Student>()
                            .eq(Student::getOrgId, UserContext.orgId())
                            .in(Student::getClassId, classIds))
                    .forEach(s -> ids.add(s.getId()));
        }
        return new ArrayList<>(ids);
    }

    public boolean canAccessStudent(Student student) {
        if (student == null) {
            return false;
        }
        Long campus = campusFilter();
        if (campus != null && student.getCampusId() != null && !Objects.equals(campus, student.getCampusId())) {
            return false;
        }
        if (isParent()) {
            SysUser user = userMapper.selectById(UserContext.userId());
            return user != null && Objects.equals(user.getStudentId(), student.getId());
        }
        if (!isTeacher()) {
            return true;
        }
        List<Long> ids = visibleStudentIds();
        return ids != null && ids.contains(student.getId());
    }

    /**
     * 经营单据（订单、合同、发票）的学员归属校验。
     * BOSS / PLATFORM_ADMIN、老师、家长沿用 {@link #canAccessStudent(Student)}；
     * SALES 不再因「非老师」直接放行，必须落在本人负责或本人线索转化的学员范围内。
     */
    public boolean canAccessBusinessStudent(Student student) {
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            return false;
        }
        if (!isSales()) {
            return canAccessStudent(student);
        }
        List<Long> visible = businessVisibleStudentIds();
        return visible != null && visible.contains(student.getId());
    }

    public boolean canAccessBusinessStudent(Long studentId) {
        if (studentId == null) {
            // 无学员的零售单据不参与学员集合过滤；受限角色不能凭任意单号访问
            return !isSales() && !isTeacher() && !isParent();
        }
        return canAccessBusinessStudent(studentMapper.selectById(studentId));
    }
}
