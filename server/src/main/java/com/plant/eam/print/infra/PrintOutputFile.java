package com.plant.eam.print.infra;

import java.io.*;
import org.springframework.web.multipart.MultipartFile;

public record PrintOutputFile(byte[] bytes) implements MultipartFile {
    public String getName() {
        return "file";
    }

    public String getOriginalFilename() {
        return "print.pdf";
    }

    public String getContentType() {
        return "application/pdf";
    }

    public boolean isEmpty() {
        return bytes.length == 0;
    }

    public long getSize() {
        return bytes.length;
    }

    public byte[] getBytes() {
        return bytes.clone();
    }

    public InputStream getInputStream() {
        return new ByteArrayInputStream(bytes);
    }

    public void transferTo(File target) throws IOException {
        try (var out = new FileOutputStream(target)) {
            out.write(bytes);
        }
    }
}
