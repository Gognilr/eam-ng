package com.plant.eam.ops.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.info.GitProperties;
import org.springframework.stereotype.Component;

@Component
class ReleaseStartup implements ApplicationRunner {
    private final ReleaseService releases;
    private final ObjectProvider<BuildProperties> builds;
    private final ObjectProvider<GitProperties> git;

    ReleaseStartup(
            ReleaseService releases,
            ObjectProvider<BuildProperties> builds,
            ObjectProvider<GitProperties> git) {
        this.releases = releases;
        this.builds = builds;
        this.git = git;
    }

    public void run(ApplicationArguments args) {
        var build = builds.getIfAvailable();
        if (build == null) return;
        var commit = git.getIfAvailable();
        releases.record(
                build.getVersion(), build.getTime(), commit == null ? null : commit.getCommitId());
    }
}
