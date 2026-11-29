package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.service.AttendanceReportExport;
import com.pandora.coreservice.service.AttendanceReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/attendance/reports")
@RequiredArgsConstructor
public class AttendanceReportController {
    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");
    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private final AttendanceReportService reports;

    @GetMapping("/day")
    public ApiResponse<AttendanceReportService.Day> day(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) UUID employeeId) {
        return ApiResponse.success(reports.dashboard(date, employeeId));
    }

    @GetMapping("/day.csv")
    public ResponseEntity<byte[]> dayCsv(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                         @RequestParam(required = false) UUID employeeId) {
        return download(date.toString(), "csv", CSV, AttendanceReportExport.csv(reports.dashboard(date, employeeId).rows()));
    }

    @GetMapping("/day.xlsx")
    public ResponseEntity<byte[]> dayXlsx(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                          @RequestParam(required = false) UUID employeeId) throws IOException {
        return download(date.toString(), "xlsx", XLSX, AttendanceReportExport.xlsx(reports.dashboard(date, employeeId).rows()));
    }

    @GetMapping("/month")
    public ApiResponse<AttendanceReportService.Month> month(@RequestParam YearMonth month,
                                                           @RequestParam(required = false) UUID employeeId) {
        return ApiResponse.success(reports.month(month, employeeId));
    }

    @GetMapping("/month.csv")
    public ResponseEntity<byte[]> csv(@RequestParam YearMonth month, @RequestParam(required = false) UUID employeeId) {
        return download(month.toString(), "csv", CSV, AttendanceReportExport.csv(reports.month(month, employeeId).rows()));
    }

    @GetMapping("/month.xlsx")
    public ResponseEntity<byte[]> xlsx(@RequestParam YearMonth month, @RequestParam(required = false) UUID employeeId)
            throws IOException {
        return download(month.toString(), "xlsx", XLSX, AttendanceReportExport.xlsx(reports.month(month, employeeId).rows()));
    }

    private static ResponseEntity<byte[]> download(String period, String extension, MediaType type, byte[] body) {
        String filename = "attendance-" + period + "." + extension;
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .body(body);
    }
}