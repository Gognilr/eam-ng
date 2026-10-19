package com.plant.eam.file.infra;

import com.plant.eam.file.spi.VirusScanner;
import java.nio.file.Path;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile({"dev", "test"})
public class DevEmptyVirusScanner implements VirusScanner {

    @Override
    public void scan(Path file) {
        // 规格：P3 3.2，开发环境空实现必须可由正式病毒扫描适配器替换。
    }
}
