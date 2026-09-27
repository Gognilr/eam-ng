package com.plant.eam.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(properties = "eam.file.storage-root=${java.io.tmpdir}/eam-test-files")
@ActiveProfiles("prod")
@Import({NoTestUsersConfiguration.class, MockMvcTestConfiguration.class})
public @interface DemoProductionTest {}
