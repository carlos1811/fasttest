package com.fasttest.compile;

import com.fasttest.project.ProjectState;
import com.fasttest.util.FtException;
import com.fasttest.util.PathsUtil;
import com.fasttest.util.ProcessUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public final class CompileService {

    public record CompileResult(List<String> compiled, boolean skipped) {}

    private CompileService() {}

    public static CompileResult compileDirty(ProjectState state) throws FtException {
        Path mainSrc = Path.of(state.mainSources);
        Path testSrc = Path.of(state.testSources);
        Path mainOut = Path.of(state.mainClasses);
        Path testOut = Path.of(state.testClasses);
        try {
            Files.createDirectories(mainOut);
            Files.createDirectories(testOut);
        } catch (IOException e) {
            throw new FtException("no se pudieron crear directorios de clases", e);
        }

        List<Path> dirtyMain = collectDirty(mainSrc, mainOut);
        List<Path> dirtyTest = collectDirty(testSrc, testOut);
        if (dirtyMain.isEmpty() && dirtyTest.isEmpty()) {
            return new CompileResult(List.of(), true);
        }

        List<String> cpEntries;
        try {
            String raw = Files.readString(Path.of(state.classpathFile));
            cpEntries = new ArrayList<>(ProjectState.splitClasspath(raw));
        } catch (IOException e) {
            throw new FtException("no se pudo leer classpath", e);
        }

        Path javaHome = Path.of(state.javaHome);
        String javac = PathsUtil.tool(javaHome, "javac");
        Path cache = PathsUtil.cacheDir(Path.of(state.projectRoot));
        List<String> compiled = new ArrayList<>();

        if (!dirtyMain.isEmpty()) {
            compileBatch(javac, ProjectState.joinClasspath(cpEntries), mainOut, mainSrc, dirtyMain, cache, "main");
            dirtyMain.forEach(p -> compiled.add(p.toString()));
        }
        if (!dirtyTest.isEmpty()) {
            List<String> testCp = new ArrayList<>();
            testCp.add(mainOut.toString());
            testCp.addAll(cpEntries);
            compileBatch(javac, ProjectState.joinClasspath(testCp), testOut, testSrc, dirtyTest, cache, "test");
            dirtyTest.forEach(p -> compiled.add(p.toString()));
        }
        return new CompileResult(compiled, false);
    }

    private static List<Path> collectDirty(Path srcRoot, Path outRoot) throws FtException {
        List<Path> dirty = new ArrayList<>();
        if (!Files.isDirectory(srcRoot)) {
            return dirty;
        }
        try (Stream<Path> walk = Files.walk(srcRoot)) {
            for (Path path : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                Path rel = srcRoot.relativize(path);
                Path classFile = outRoot.resolve(rel.toString().replace(".java", ".class"));
                if (needsCompile(path, classFile)) {
                    dirty.add(path);
                }
            }
        } catch (IOException e) {
            throw new FtException("error recorriendo " + srcRoot, e);
        }
        return dirty;
    }

    private static boolean needsCompile(Path src, Path cls) {
        try {
            if (!Files.isRegularFile(cls)) {
                return true;
            }
            FileTime st = Files.getLastModifiedTime(src);
            FileTime ct = Files.getLastModifiedTime(cls);
            return st.compareTo(ct) > 0;
        } catch (IOException e) {
            return true;
        }
    }

    private static void compileBatch(
            String javac,
            String classpath,
            Path outDir,
            Path srcRoot,
            List<Path> sources,
            Path cache,
            String label) throws FtException {
        if (!Files.isRegularFile(Path.of(javac))) {
            throw new FtException("javac no encontrado: " + javac);
        }
        Path argfile = cache.resolve("javac-" + label + ".args");
        List<String> args = new ArrayList<>();
        args.add("-encoding");
        args.add("UTF-8");
        args.add("-parameters");
        args.add("-cp");
        args.add(classpath);
        args.add("-d");
        args.add(PathsUtil.pathForTools(outDir));
        args.add("-sourcepath");
        args.add(PathsUtil.pathForTools(srcRoot));
        for (Path s : sources) {
            args.add(PathsUtil.pathForTools(s));
        }
        PathsUtil.writeArgfile(argfile, args);

        List<String> cmd = List.of(javac, "@" + PathsUtil.pathForTools(argfile));
        ProcessUtil.Result r = ProcessUtil.run(cmd, null, null);
        if (!r.ok()) {
            throw new FtException("javac (" + label + ") falló:\n" + r.combined());
        }
    }
}
