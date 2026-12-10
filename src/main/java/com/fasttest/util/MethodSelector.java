package com.fasttest.util;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Ayuda a formar {@code --select-method} de JUnit Console: métodos parametrizados necesitan
 * tipos ({@code Clase#metodo(java.lang.String)}), no solo el nombre.
 */
public final class MethodSelector {

    public record MethodRef(String name, String descriptor) {}

    private MethodSelector() {}

    /**
     * Selector JUnit para un método, o {@code null} si conviene ejecutar la clase entera
     * (sobrecarga / no encontrado).
     *
     * @return p.ej. {@code com.foo.Bar#baz(java.lang.String,int)} o {@code com.foo.Bar#baz}
     */
    public static String selectMethod(Path classFile, String fqcn, String methodName) throws FtException {
        List<MethodRef> matches = new ArrayList<>();
        try {
            for (MethodRef m : readMethods(classFile)) {
                if (m.name().equals(methodName) && !m.name().startsWith("<")) {
                    matches.add(m);
                }
            }
        } catch (IOException e) {
            throw new FtException("no se pudo leer " + classFile + ": " + e.getMessage(), e);
        }
        if (matches.isEmpty()) {
            return null;
        }
        if (matches.size() > 1) {
            // Sobrecargas: JUnit no puede elegir solo por nombre.
            return null;
        }
        MethodRef m = matches.get(0);
        String params = junitParams(m.descriptor());
        if (params == null) {
            return null;
        }
        if (params.isEmpty()) {
            return fqcn + "#" + methodName;
        }
        return fqcn + "#" + methodName + "(" + params + ")";
    }

    /** {@code (Ljava/lang/String;I)V} → {@code java.lang.String, int}; null si no se puede. */
    static String junitParams(String descriptor) {
        if (descriptor == null || descriptor.length() < 3 || descriptor.charAt(0) != '(') {
            return null;
        }
        int end = descriptor.indexOf(')');
        if (end < 0) {
            return null;
        }
        String body = descriptor.substring(1, end);
        if (body.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        int i = 0;
        while (i < body.length()) {
            int dims = 0;
            while (i < body.length() && body.charAt(i) == '[') {
                dims++;
                i++;
            }
            if (i >= body.length()) {
                return null;
            }
            char c = body.charAt(i);
            String type;
            if (c == 'L') {
                int semi = body.indexOf(';', i);
                if (semi < 0) {
                    return null;
                }
                type = body.substring(i + 1, semi).replace('/', '.');
                i = semi + 1;
            } else {
                type = switch (c) {
                    case 'Z' -> "boolean";
                    case 'B' -> "byte";
                    case 'C' -> "char";
                    case 'S' -> "short";
                    case 'I' -> "int";
                    case 'J' -> "long";
                    case 'F' -> "float";
                    case 'D' -> "double";
                    case 'V' -> "void";
                    default -> null;
                };
                if (type == null) {
                    return null;
                }
                i++;
            }
            parts.add(type + "[]".repeat(dims));
        }
        return String.join(", ", parts);
    }

    static List<MethodRef> readMethods(Path classFile) throws IOException {
        List<MethodRef> out = new ArrayList<>();
        try (InputStream raw = Files.newInputStream(classFile);
                DataInputStream in = new DataInputStream(raw)) {
            if (in.readInt() != 0xCAFEBABE) {
                return out;
            }
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int cpCount = in.readUnsignedShort();
            String[] utf8 = new String[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> { // Utf8
                        byte[] b = in.readNBytes(in.readUnsignedShort());
                        utf8[i] = new String(b, java.nio.charset.StandardCharsets.UTF_8);
                    }
                    case 7, 8, 16, 19, 20 -> in.readUnsignedShort();
                    case 15 -> {
                        in.readUnsignedByte();
                        in.readUnsignedShort();
                    }
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> {
                        in.readInt();
                    }
                    case 5, 6 -> {
                        in.readLong();
                        i++;
                    }
                    default -> {
                        return out;
                    }
                }
            }
            in.readUnsignedShort(); // access
            in.readUnsignedShort(); // this
            in.readUnsignedShort(); // super
            int interfaces = in.readUnsignedShort();
            for (int i = 0; i < interfaces; i++) {
                in.readUnsignedShort();
            }
            int fields = in.readUnsignedShort();
            for (int i = 0; i < fields; i++) {
                skipMember(in);
            }
            int methods = in.readUnsignedShort();
            for (int i = 0; i < methods; i++) {
                in.readUnsignedShort(); // access
                int nameIdx = in.readUnsignedShort();
                int descIdx = in.readUnsignedShort();
                String name = nameIdx < utf8.length ? utf8[nameIdx] : null;
                String desc = descIdx < utf8.length ? utf8[descIdx] : null;
                if (name != null && desc != null) {
                    out.add(new MethodRef(name, desc));
                }
                int attrs = in.readUnsignedShort();
                for (int a = 0; a < attrs; a++) {
                    in.readUnsignedShort();
                    int len = in.readInt();
                    in.skipBytes(len);
                }
            }
        }
        return out;
    }

    private static void skipMember(DataInputStream in) throws IOException {
        in.readUnsignedShort();
        in.readUnsignedShort();
        in.readUnsignedShort();
        int attrs = in.readUnsignedShort();
        for (int a = 0; a < attrs; a++) {
            in.readUnsignedShort();
            int len = in.readInt();
            in.skipBytes(len);
        }
    }
}
