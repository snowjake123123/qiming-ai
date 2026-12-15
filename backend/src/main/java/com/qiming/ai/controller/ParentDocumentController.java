package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.service.ContractService;
import com.qiming.ai.service.InvoiceService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * P0-4 家长端账单凭证：本人孩子的合同与发票，家长账号只在这里读取汇总列表；
 * 签署与申请分别走 /api/contracts/{id}/sign 与 /api/invoices/apply（服务层校验孩子归属）。
 */
@RestController
@RequestMapping("/api/parent")
@RequiredArgsConstructor
public class ParentDocumentController {

    private final ContractService contractService;
    private final InvoiceService invoiceService;

    /**
     * 我的合同：含待签署与已签署
     */
    @GetMapping("/contracts")
    public Result<List<Map<String, Object>>> contracts() {
        return Result.ok(contractService.parentContracts());
    }

    /**
     * 我的发票：含待开具、已开具与已驳回
     */
    @GetMapping("/invoices")
    public Result<List<Map<String, Object>>> invoices() {
        return Result.ok(invoiceService.parentInvoices());
    }
}
