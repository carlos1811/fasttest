package com.fasttest.init;

import com.fasttest.classpath.ClasspathService;
import com.fasttest.project.ProjectState;
import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.PomUtil;

import java.nio.file.Files;
import java.nio.file.Path;

public final class InitService {

    public record Summary(Path cacheDir, Path javaHome, Integer javaRelease, int classpathEntries) {}

    private InitService() {}

    public static Summary init(Path project) throws FtException {
        Path pom = project.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            throw new FtException("no hay pom.xml en " + project);
        }
        Path cache = PathsUtil.cacheDir(project);
        Path javaHome = PathsUtil.findJavaHome();
        String pomHash = PathsUtil.hashFile(pom);
        Integer javaRelease = PomUtil.readCompilerRelease(pom);
        Path cpFile = ClasspathService.resolveAndCache(project, cache, javaHome);
        Path console = ClasspathService.ensureConsoleJar(cache);

        ProjectState state =
                ProjectState.createNew(project, javaHome, pomHash, cpFile, console, javaRelease);
        state.save(project);

        int n;
        try {
            n = ProjectState.splitClasspath(Files.readString(cpFile)).size();
        } catch (Exception e) {
            n = 0;
        }
        return new Summary(cache, javaHome, javaRelease, n);
    }
}
