package com.fasttest;

import com.fasttest.cmd.Commands;
import com.fasttest.util.AsciiPrintStream;
import com.fasttest.util.FtException;

import java.io.FileDescriptor;
import java.io.FileOutputStream;

/**
 * CLI: fasttest init | run | status
 */
public final class FastTestMain {

    public static void main(String[] args) {
        System.setOut(new AsciiPrintStream(new FileOutputStream(FileDescriptor.out)));
        System.setErr(new AsciiPrintStream(new FileOutputStream(FileDescriptor.err)));
        int runtime = Runtime.version().feature();
        if (runtime < 17) {
            System.err.println("error: FastTest necesita Java 17+ para arrancar (ahora: "
                    + runtime + " @ " + System.getProperty("java.home")
                    + "). Usa java/JAVA_HOME 17, 21 o 25+; el JDK del proyecto se elige aparte"
                    + " según el release del pom.");
            System.exit(1);
        }
        try {
            int code = Commands.dispatch(args);
            System.exit(code);
        } catch (FtException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        } catch (Exception e) {
            System.err.println("error: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private FastTestMain() {}
}
