package com.roamly.merchant.service;

import com.roamly.merchant.repository.MerchantApplicationExportRepository;
import com.roamly.merchant.security.AdminAuthorityService;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.identity.AdminAuthority;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;

/** 生成与单体兼容的入驻申请同步XLSX，只读取merchant自有事实。 */
@Service
public class MerchantApplicationExportService {
    private static final int MAX_ROWS = 10_000;
    private static final String PERMISSION = "MERCHANT_APPLICATION_REVIEW";
    private static final List<String> RESOURCES = List.of(
            "merchant-applications", "merchant_applications", "applications");
    private static final List<String> HEADERS = List.of(
            "ID", "merchantAccountId", "状态", "shopName", "cityCode",
            "submittedAt", "reviewedAt");
    private final AdminAuthorityService authority;
    private final MerchantApplicationExportRepository repository;

    public MerchantApplicationExportService(AdminAuthorityService authority,
            MerchantApplicationExportRepository repository) {
        this.authority = authority;
        this.repository = repository;
    }

    /** 先识别资源，再实时校验入驻审核权限并生成最多10000行的XLSX。 */
    public ExportFile export(String resource, HttpServletRequest request) {
        String normalized = normalize(resource);
        if (!RESOURCES.contains(normalized)) {
            throw BusinessException.badRequest("EXPORT_RESOURCE_INVALID", "不支持的导出资源");
        }
        AdminAuthority current = currentAuthority(request);
        if (current == null || current.permissions() == null
                || !current.permissions().contains(PERMISSION)) {
            throw BusinessException.forbidden("ADMIN_FORBIDDEN", "当前管理员无权执行该操作");
        }
        List<List<String>> records = repository.exportRows();
        if (records.size() > MAX_ROWS) {
            throw BusinessException.badRequest(
                    "EXPORT_TOO_LARGE", "导出数据超过单次 10000 行限制");
        }
        var rows = new ArrayList<List<String>>(records.size() + 1);
        rows.add(HEADERS);
        rows.addAll(records);
        return new ExportFile("roamly-" + normalized + ".xlsx", xlsx(rows));
    }

    private AdminAuthority currentAuthority(HttpServletRequest request) {
        Object existing = request.getAttribute(AdminAuthorityService.ATTRIBUTE);
        return existing instanceof AdminAuthority value
                ? value : authority.authorize(request, PERMISSION);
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
            throw new BusinessException(500, "EXPORT_FAILED", "导出文件生成失败", exception);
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

    public record ExportFile(String fileName, byte[] content) {
        public ExportFile { content = content.clone(); }
        @Override public byte[] content() { return content.clone(); }
    }
}
