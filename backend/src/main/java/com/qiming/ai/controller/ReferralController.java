package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.entity.Referral;
import com.qiming.ai.service.ReferralService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 老带新：推荐记录、自动建线索、签约回写与奖励发放
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ReferralController {

    private final ReferralService referralService;
    private final ScopeService scopeService;

    @GetMapping("/referrals")
    public Result<Map<String, Object>> list(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String keyword) {
        scopeService.requireNotTeacher();
        return Result.ok(referralService.list(status, keyword));
    }

    @PostMapping("/referrals")
    public Result<Map<String, Object>> create(@RequestBody ReferralService.Draft draft) {
        scopeService.requireNotTeacher();
        Referral referral = referralService.create(draft);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", referral.getId());
        view.put("leadId", referral.getLeadId());
        view.put("status", referral.getStatus());
        return Result.ok(view);
    }

    @PutMapping("/referrals/{id}/status")
    public Result<Map<String, Object>> updateStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return Result.ok(referralService.updateStatus(id, body == null ? null : String.valueOf(body.get("status"))));
    }

    @PostMapping("/referrals/{id}/reward")
    public Result<Map<String, Object>> reward(@PathVariable Long id,
                                              @RequestBody(required = false) ReferralService.RewardRequest request) {
        return Result.ok(referralService.reward(id, request));
    }
}
