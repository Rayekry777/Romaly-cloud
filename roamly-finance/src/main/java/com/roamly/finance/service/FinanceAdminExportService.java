package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceExportRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;

/** 生成与单体兼容的同步XLSX，只导出finance拥有的数据。 */
@Service
public class FinanceAdminExportService {
    private static final int MAX_ROWS = 10_000;
    private final FinanceAdminAuthorityService admins;
    private final FinanceExportRepository repository;

    public FinanceAdminExportService(FinanceAdminAuthorityService admins,
            FinanceExportRepository repository) {
        this.admins = admins;
        this.repository = repository;
    }

    /** 校验资源和对应权限，生成最多10000行的单工作表XLSX。 */
    public ExportFile export(String resource) {
        String normalized = normalize(resource);
        ExportType type = ExportType.parse(normalized);
        admins.current(type.permission);
        List<List<String>> records = switch (type) {
            case REFUNDS -> repository.refunds();
            case LEDGER -> repository.ledger();
            case SETTLEMENTS -> repository.settlements();
        };
        if (records.size() > MAX_ROWS) {
            throw FinanceBusinessException.badRequest(
                    "EXPORT_TOO_LARGE", "导出数据超过单次 10000 行限制");
        }
        var rows = new ArrayList<List<String>>(records.size() + 1);
        rows.add(type.headers);
        rows.addAll(records);
        return new ExportFile("roamly-" + normalized + ".xlsx", xlsx(rows));
    }

    private String normalize(String resource) {
        return resource == null ? "" : resource.trim().toLowerCase(Locale.ROOT);
    }

    private byte[] xlsx(List<List<String>> rows) {
        try (var output = new ByteArrayOutputStream(); var zip = new ZipOutputStream(output)) {
            put(zip, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/></Types>");
            put(zip, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
            put(zip, "xl/workbook.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"Roamly\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            put(zip, "xl/_rels/workbook.xml.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
            var sheet = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");
            for (int row = 0; row < rows.size(); row++) {
                sheet.append("<row r=\"").append(row + 1).append("\">");
                List<String> values = rows.get(row);
                for (int column = 0; column < values.size(); column++) {
                    sheet.append("<c r=\"").append(columnName(column)).append(row + 1)
                            .append("\" t=\"inlineStr\"><is><t>")
                            .append(xml(safeCell(values.get(column))))
                            .append("</t></is></c>");
                }
                sheet.append("</row>");
            }
            sheet.append("</sheetData></worksheet>");
            put(zip, "xl/worksheets/sheet1.xml", sheet.toString());
            zip.finish();
            return output.toByteArray();
        } catch (IOException exception) {
            throw new FinanceBusinessException(
                    500, "EXPORT_FAILED", "导出文件生成失败", exception);
        }
    }

    private String safeCell(String value) {
        if (value == null || value.isEmpty()) return "";
        char first = value.charAt(0);
        return first == '=' || first == '+' || first == '-' || first == '@'
                ? "'" + value : value;
    }

    private String xml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String columnName(int column) {
        var result = new StringBuilder();
        for (int value = column + 1; value > 0; value = (value - 1) / 26) {
            result.append((char) ('A' + (value - 1) % 26));
        }
        return result.reverse().toString();
    }

    private void put(ZipOutputStream zip, String name, String value) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    enum ExportType {
        REFUNDS("REFUND_MANAGE", List.of(
                "ID", "voucherId", "orderId", "userId", "amount", "状态",
                "reason", "requestedTime", "processedTime")),
        LEDGER("COMMISSION_MANAGE", List.of(
                "ID", "门店 ID", "orderId", "entryType", "accountSide", "amount",
                "occurredTime")),
        SETTLEMENTS("SETTLEMENT_MANAGE", List.of(
                "ID", "门店 ID", "settlementDate", "totalAmount", "状态",
                "failureReason", "processedTime"));

        private final String permission;
        private final List<String> headers;

        ExportType(String permission, List<String> headers) {
            this.permission = permission;
            this.headers = headers;
        }

        static ExportType parse(String resource) {
            return switch (resource) {
                case "refunds" -> REFUNDS;
                case "ledger", "ledger-entries", "ledger_entries" -> LEDGER;
                case "settlements", "settlement" -> SETTLEMENTS;
                default -> throw FinanceBusinessException.badRequest(
                        "EXPORT_RESOURCE_INVALID", "不支持的导出资源");
            };
        }
    }

    public record ExportFile(String fileName, byte[] content) {
        public ExportFile { content = content.clone(); }
        @Override public byte[] content() { return content.clone(); }
    }
}
