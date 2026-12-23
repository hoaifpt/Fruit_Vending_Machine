package com.fruitmachine.backend.customerreport.controller;

import com.fruitmachine.backend.customerreport.dto.OrderReportFormResponse;
import com.fruitmachine.backend.customerreport.dto.OrderReportRequest;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.customerreport.dto.PublicReportRequest;
import com.fruitmachine.backend.customerreport.dto.ReportFormResponse;
import com.fruitmachine.backend.customerreport.dto.ReportSubmittedResponse;
import com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver;
import com.fruitmachine.backend.customerreport.service.PublicReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
@RequestMapping(produces = "application/json")
@SecurityRequirements
@Tag(name = "Public Reports", description = "Customer incident reports from the public web form (issue #74, WF-02). No authentication: the machine, "
        + "or the order (issue #113), is identified by the token in the kiosk QR. Rate limited per client address (429 + Retry-After).")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Unknown or rotated token; for a machine link also an INACTIVE machine (same body)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Too many requests from this source or for this machine; see Retry-After", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class PublicReportController {
    private final PublicReportService service;
    private final ClientIpResolver clients;

    @GetMapping("/api/v1/public/report-forms/{reportToken}")
    @Operation(operationId = "getReportForm", summary = "Form information for a machine's report QR",
            description = "Public, kind MACHINE. Machine name and code, its report types with their required fields, the consent text and the photo limits. 30 requests / minute / source.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Form information")
    public ResponseEntity<ApiResponse<ReportFormResponse>> form(@PathVariable @Parameter(description = "Report token from the QR.") String reportToken) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Report form retrieved", service.form(reportToken)));
    }

    @PostMapping(path = "/api/v1/public/report-forms/{reportToken}/reports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(operationId = "submitCustomerReport", summary = "Submit a customer incident report",
            description = "Public, multipart/form-data: part `report` (application/json) and 0..3 `photos` (JPEG or PNG by content, at most 10 MB and "
                    + "25 megapixels each; re-encoded without metadata). Types MACHINE_FAULT, SCREEN_FAULT and OTHER (issue #114; a type of the "
                    + "order form is 400 REPORT_TYPE_NOT_ALLOWED); description is required, contact optional; consent must be true; every wrong field is named in fieldErrors; unknown fields are 400. Every accepted "
                    + "submission gets the same 201 body, whatever the order state; a filled honeypot (website) is accepted and not stored. "
                    + "5 submissions / minute / source and 60 / hour / machine, counted before validation.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Report accepted"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Validation failed", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "Request larger than 55 MB", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ReportSubmittedResponse>> submit(@PathVariable @Parameter(description = "Report token from the QR.") String reportToken,
            @RequestPart("report") PublicReportRequest report,
            @RequestPart(name = "photos", required = false) @Parameter(description = "0..3 photos.") List<MultipartFile> photos,
            HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Report submitted", service.submit(reportToken, report, photos, clients.resolve(request))));
    }

    @GetMapping("/api/v1/public/order-reports/{orderToken}")
    @Operation(operationId = "getOrderReportForm", summary = "Form information for the report link of an order",
            description = "Public (issue #113). The order shown read-only (machine, order code, product, amount, time; nothing about the payment), the report types with "
                    + "their required fields and the photo limits. 410 from 7 days after the order on. 30 requests / minute / source.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Form information"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "410", description = "The link has expired; message tells the customer whom to contact", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<OrderReportFormResponse>> orderForm(@PathVariable @Parameter(description = "Order token from the link.") String orderToken) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Report form retrieved", service.orderForm(orderToken)));
    }

    @PostMapping(path = "/api/v1/public/order-reports/{orderToken}/reports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(operationId = "submitOrderReport", summary = "Submit a report about the order of the link",
            description = "Public (issue #113), multipart/form-data like the machine form but without orderCode (sending it is 400): order and machine come from the link. "
                    + "Types PAID_NOT_RECEIVED, WRONG_ITEM and SPOILED_FRUIT (issue #114): name, phone, description and the bank account for the refund are required, "
                    + "WRONG_ITEM and SPOILED_FRUIT also need a photo; every missing field is named in fieldErrors. The account is stored encrypted and deleted after 30 days. "
                    + "While the order has an open report, the submission is added to it as a follow-up (no new work order or report notification); the 201 body is "
                    + "the same either way. 5 submissions / minute / source and 60 / hour / machine (shared with the machine form), counted before validation.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Report accepted"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Validation failed", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "410", description = "The link has expired", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "Request larger than 55 MB", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ReportSubmittedResponse>> submitForOrder(@PathVariable @Parameter(description = "Order token from the link.") String orderToken,
            @RequestPart("report") OrderReportRequest report,
            @RequestPart(name = "photos", required = false) @Parameter(description = "0..3 photos.") List<MultipartFile> photos,
            HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Report submitted", service.submitForOrder(orderToken, report, photos, clients.resolve(request))));
    }
}
