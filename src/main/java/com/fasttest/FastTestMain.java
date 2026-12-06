package com.fasttest;

import com.fasttest.cmd.Commands;
import com.fasttest.util.FtException;

/**
 * CLI: fasttest init | run | status
 */
public final class FastTestMain {

    public static void main(String[] args) {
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
