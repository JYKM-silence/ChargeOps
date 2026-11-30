package com.chargeops.controller.admin;

import com.chargeops.analytics.AnalyticsQuery.PaymentScope;
import com.chargeops.analytics.AnalyticsQuestionParser;
import com.chargeops.analytics.AnalyticsService;
import com.chargeops.analytics.AnalyticsService.DetailRequest;
import com.chargeops.analytics.AnalyticsService.Report;
import com.chargeops.exception.ParamErrorException;
import com.chargeops.result.PageResult;
import com.chargeops.result.Result;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/analytics")
@Tag(name = "管理端-充电经营问数")
@RequiredArgsConstructor
public class AnalyticsController {

    private final AnalyticsService analytics;
    private final AnalyticsQuestionParser parser;

    @GetMapping("/overview")
    public Result<Report> overview() {
        return Result.success(analytics.overview());
    }

    @PostMapping("/ask")
    public Result<Answer> ask(@Valid @RequestBody Question request) {
        var parsed = parser.parse(request.question(), request.paymentScope());
        if (parsed.query() == null) {
            return Result.success(new Answer(null, parsed.clarification()));
        }
        try {
            return Result.success(new Answer(analytics.report(parsed.query()), null));
        } catch (ParamErrorException ex) {
            return Result.success(new Answer(null, ex.getMessage()));
        }
    }

    @PostMapping("/details")
    public Result<PageResult> details(@RequestBody DetailRequest request) {
        return Result.success(analytics.details(request));
    }

    public record Question(@NotBlank(message = "请输入经营数据问题")
                           @Size(max = AnalyticsQuestionParser.MAX_QUESTION_LENGTH, message = "问题最多 300 字") String question,
                           PaymentScope paymentScope) {}

    public record Answer(Report report, String clarification) {}
}
