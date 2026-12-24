package com.mmujtabamain.lmpmc.natives;

/** A non-OK status returned across the LMP flat C ABI. */
public final class NativeLmpException extends RuntimeException
{
    private final int status;
    private final String operation;

    public NativeLmpException(String operation, int status)
    {
        super(operation + " failed with LMP status " + status + " (" + name(status) + ")");
        this.operation = operation;
        this.status = status;
    }

    public int status()
    {
        return status;
    }

    public String operation()
    {
        return operation;
    }

    static void check(int status, String operation)
    {
        if (status != NativeLmp.OK) throw new NativeLmpException(operation, status);
    }

    static String name(int status)
    {
        return switch (status)
        {
            case NativeLmp.OK -> "OK";
            case NativeLmp.INVALID_ARGUMENT -> "INVALID_ARGUMENT";
            case NativeLmp.INVALID_HANDLE -> "INVALID_HANDLE";
            case NativeLmp.INVALID_ENUM -> "INVALID_ENUM";
            case NativeLmp.TOO_LARGE -> "TOO_LARGE";
            case NativeLmp.NOT_READY -> "NOT_READY";
            case NativeLmp.UNAUTHORIZED -> "UNAUTHORIZED";
            case NativeLmp.BACKPRESSURE -> "BACKPRESSURE";
            case NativeLmp.UNSUPPORTED -> "UNSUPPORTED";
            case NativeLmp.NOT_FOUND -> "NOT_FOUND";
            case NativeLmp.BUFFER_TOO_SMALL -> "BUFFER_TOO_SMALL";
            case NativeLmp.ABI_MISMATCH -> "ABI_MISMATCH";
            case NativeLmp.INTERNAL -> "INTERNAL";
            default -> "UNKNOWN";
        };
    }
}
