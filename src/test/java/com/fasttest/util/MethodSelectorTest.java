package com.fasttest.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MethodSelectorTest {

    @Test
    void junitParamsPrimitivesAndObjects() {
        assertEquals("", MethodSelector.junitParams("()V"));
        assertEquals("int", MethodSelector.junitParams("(I)V"));
        assertEquals("java.lang.String, int", MethodSelector.junitParams("(Ljava/lang/String;I)V"));
        assertEquals("java.lang.String[]", MethodSelector.junitParams("([Ljava/lang/String;)V"));
        assertEquals("int[][], boolean", MethodSelector.junitParams("([[IZ)V"));
        assertNull(MethodSelector.junitParams("broken"));
    }

    @Test
    void selectMethodFromThisTestClass() throws Exception {
        Path cls = Path.of("target/test-classes/com/fasttest/util/MethodSelectorTest.class");
        if (!cls.toFile().isFile()) {
            return; // aún no compilado en este ciclo
        }
        String sel = MethodSelector.selectMethod(
                cls, "com.fasttest.util.MethodSelectorTest", "junitParamsPrimitivesAndObjects");
        assertEquals(
                "com.fasttest.util.MethodSelectorTest#junitParamsPrimitivesAndObjects", sel);
    }

    @Test
    void purgeOrphansRemovesClassWithoutSource() throws Exception {
        Path tmp = Path.of("target/orphan-purge-test");
        ClassFileUtil.deleteTree(tmp);
        Path src = tmp.resolve("src");
        Path out = tmp.resolve("classes");
        FilesCreate(src.resolve("keep/Keep.java"), "class Keep {}");
        FilesCreate(out.resolve("keep/Keep.class"), "dummy");
        FilesCreate(out.resolve("gone/Gone.class"), "dummy");
        FilesCreate(out.resolve("gone/Gone$Nested.class"), "dummy");
        int n = com.fasttest.compile.CompileService.purgeOrphanClasses(java.util.List.of(src), out);
        assertTrue(n >= 2, "removed=" + n);
        assertTrue(java.nio.file.Files.isRegularFile(out.resolve("keep/Keep.class")));
        assertTrue(java.nio.file.Files.notExists(out.resolve("gone/Gone.class")));
        assertTrue(java.nio.file.Files.notExists(out.resolve("gone/Gone$Nested.class")));
        ClassFileUtil.deleteTree(tmp);
    }

    private static void FilesCreate(Path p, String content) throws Exception {
        java.nio.file.Files.createDirectories(p.getParent());
        java.nio.file.Files.writeString(p, content);
    }
}
