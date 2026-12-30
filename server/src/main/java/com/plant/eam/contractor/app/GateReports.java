package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

public final class GateReports {
    private GateReports() {}

    record Exchange(UUID person, String name, String group, LocalDate end, byte[] face) {}

    private static String csv(String value) {
        String safe = value == null ? "" : value.replace("\n", " ").replace("\r", " ");
        if (safe.stripLeading().matches("^[=+@-].*")) safe = "'" + safe;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    static byte[] exchange(List<Exchange> data) {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            var text = new StringBuilder("\ufeff编号,姓名,权限组,有效期,操作,照片\r\n");
            var photos = new LinkedHashMap<UUID, byte[]>();
            for (var item : data) {
                text.append(item.person())
                        .append(",")
                        .append(csv(item.name()))
                        .append(",")
                        .append(csv(item.group()))
                        .append(",");
                if (item.end() == null) text.append(",撤销,");
                else {
                    if (item.face() == null) throw conflict();
                    photos.put(item.person(), item.face());
                    text.append(item.end())
                            .append(",授权,photos/")
                            .append(item.person())
                            .append(".jpg");
                }
                text.append("\r\n");
            }
            zip.putNextEntry(new ZipEntry("persons.csv"));
            zip.write(text.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            for (var photo : photos.entrySet()) {
                zip.putNextEntry(new ZipEntry("photos/" + photo.getKey() + ".jpg"));
                zip.write(photo.getValue());
                zip.closeEntry();
            }
        } catch (IOException error) {
            throw conflict();
        }
        return bytes.toByteArray();
    }

    public static byte[] muster(List<Occupant> people) {
        try (var book = new XSSFWorkbook();
                var bytes = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("应急清点");
            var header = sheet.createRow(0);
            var columns = List.of("实际登记区域", "姓名", "单位", "入厂单", "入场时间", "准入异常", "现场核对");
            for (int i = 0; i < columns.size(); i++) {
                header.createCell(i).setCellValue(columns.get(i));
                sheet.setColumnWidth(i, 24 * 256);
            }
            for (var p : people) {
                var row = sheet.createRow(sheet.getLastRowNum() + 1);
                var values =
                        List.of(
                                p.area(),
                                p.name(),
                                p.company(),
                                p.number(),
                                p.enteredAt().toString(),
                                p.expired() ? "失效仍在场" : "");
                for (int i = 0; i < values.size(); i++)
                    row.createCell(i).setCellValue(values.get(i));
            }
            sheet.createFreezePane(0, 1);
            book.write(bytes);
            return bytes.toByteArray();
        } catch (IOException error) {
            throw conflict();
        }
    }

    public static byte[] qr(String value) {
        try (var out = new ByteArrayOutputStream()) {
            var code =
                    new com.google.zxing.qrcode.QRCodeWriter()
                            .encode(value, com.google.zxing.BarcodeFormat.QR_CODE, 320, 320);
            var image =
                    new java.awt.image.BufferedImage(
                            code.getWidth(),
                            code.getHeight(),
                            java.awt.image.BufferedImage.TYPE_BYTE_BINARY);
            for (int x = 0; x < code.getWidth(); x++)
                for (int y = 0; y < code.getHeight(); y++)
                    image.setRGB(x, y, code.get(x, y) ? 0 : 0xffffff);
            javax.imageio.ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException | com.google.zxing.WriterException error) {
            throw conflict();
        }
    }
}
