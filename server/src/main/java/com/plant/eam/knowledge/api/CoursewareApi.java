package com.plant.eam.knowledge.api;

import java.util.*;

public interface CoursewareApi {
    record Course(UUID id, String title, String body, UUID fileId, String mime) {}

    Course notice(UUID versionId);

    List<Course> notices();

    Course course(UUID versionId);
}
