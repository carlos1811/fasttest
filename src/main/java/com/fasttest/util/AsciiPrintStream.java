package com.fasttest.util;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Salida en ASCII puro: la página de códigos de la consola (cp850, cp1252, UTF-8...) no siempre
 * coincide con la de la JVM, sobre todo con la salida redirigida en Windows, y los acentos salían
 * como {@code s�}. Se quitan tildes y se sustituye la tipografía (—, …, «») por equivalentes ASCII.
 */
public final class AsciiPrintStream extends PrintStream {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    public AsciiPrintStream(OutputStream out) {
        super(out, true, StandardCharsets.US_ASCII);
    }

    public static String toAscii(String s) {
        if (s == null) {
            return null;
        }
        boolean ascii = true;
        for (int i = 0; i < s.length() && ascii; i++) {
            ascii = s.charAt(i) < 128;
        }
        if (ascii) {
            return s;
        }
        String t = s.replace('—', '-').replace('–', '-').replace("…", "...")
                .replace('«', '"').replace('»', '"').replace('“', '"').replace('”', '"')
                .replace('‘', '\'').replace('’', '\'').replace('¿', '?').replace('¡', '!')
                .replace('→', '>').replace("ß", "ss").replace('º', 'o').replace('ª', 'a');
        t = MARKS.matcher(Normalizer.normalize(t, Normalizer.Form.NFD)).replaceAll("");
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            sb.append(c < 128 ? c : '?');
        }
        return sb.toString();
    }

    @Override
    public void print(String s) {
        super.print(toAscii(s));
    }

    @Override
    public void print(Object obj) {
        print(String.valueOf(obj));
    }

    @Override
    public void println(String s) {
        synchronized (this) {
            print(s);
            println();
        }
    }

    @Override
    public void println(Object obj) {
        println(String.valueOf(obj));
    }
}
