package com.jide.app.toolchain;

public final class ProgramRunProtocol {
    private ProgramRunProtocol() { }
    public static final int START = 1, INPUT = 2, EOF = 3, STOP = 4, EVENT_ACK = 5;
    public static final int READY = 101, OUTPUT = 102, INPUT_RESULT = 103,
            INPUT_CLOSED = 104, FINISHED = 105, EXECUTION_FINISHED = 106, PROCESS_STARTED = 107;
    public static final String TOKEN = "session", SEQUENCE = "sequence", REQUEST = "request",
            TEXT = "text", ACCEPTED = "accepted", STOPPED = "stopped", ERROR = "error",
            LOG = "log", DEX = "dex", OPT = "opt", MAIN = "main", ARGS = "args", VM_OPTIONS = "vm_options",
            OWNER_PID = "owner_pid", RUNNER_PID = "runner_pid";
    public static final int MAX_INPUT_CHARS = 16 * 1024;
}
