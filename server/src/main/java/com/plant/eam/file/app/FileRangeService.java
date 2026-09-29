package com.plant.eam.file.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.file.api.FilePayload;
import com.plant.eam.file.domain.FileErrors;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class FileRangeService {

    private final FileApi fileApi;

    public FileRangeService(FileApi fileApi) {
        this.fileApi = fileApi;
    }

    public FileRangePayload content(UUID fileId, String rangeHeader) {
        FilePayload original = fileApi.content(fileId, false);
        RangeSelection selected = selectRange(rangeHeader, original.content().length);
        byte[] content =
                Arrays.copyOfRange(original.content(), selected.start(), selected.end() + 1);
        FilePayload partial = new FilePayload(content, original.mimeType(), original.fileName());
        String contentRange =
                "bytes "
                        + selected.start()
                        + "-"
                        + selected.end()
                        + "/"
                        + original.content().length;
        return new FileRangePayload(partial, contentRange);
    }

    private static RangeSelection selectRange(String header, int length) {
        try {
            if (length <= 0 || !header.startsWith("bytes=") || header.contains(",")) {
                throw new IllegalArgumentException();
            }
            String[] endpoints = header.substring("bytes=".length()).split("-", -1);
            if (endpoints.length != 2) { // hardcode-ok: HTTP Range 的 bytes 格式固定为起点与终点两个字段。
                throw new IllegalArgumentException();
            }
            long start;
            long end;
            if (endpoints[0].isEmpty()) {
                long suffixLength = Long.parseLong(endpoints[1]);
                if (suffixLength <= 0) {
                    throw new IllegalArgumentException();
                }
                start = Math.max(0, length - suffixLength);
                end = length - 1L;
            } else {
                start = Long.parseLong(endpoints[0]);
                end = endpoints[1].isEmpty() ? length - 1L : Long.parseLong(endpoints[1]);
            }
            if (start < 0 || start >= length || end < start) {
                throw new IllegalArgumentException();
            }
            return new RangeSelection((int) start, (int) Math.min(end, length - 1L));
        } catch (RuntimeException exception) {
            throw new BizException(FileErrors.RANGE_INVALID);
        }
    }

    private record RangeSelection(int start, int end) {}
}
