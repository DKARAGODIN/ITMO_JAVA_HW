package ru.itmo;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;


//Сколько стоит исключение? Сравните возврат кода ошибки, выброс исключения с полным стектрейсом
// и выброс исключения без стектрейса (конструктор Throwable(String, Throwable, boolean, boolean)).
// Как результат зависит от глубины стека в момент выброса? Глубину задайте через @Param.
// Отдельно проверьте, что будет, если исключение создать один раз и выбрасывать повторно.

@State(Scope.Thread)
public class ExceptionBench {

    @Param({"1", "8", "32"})
    public int depth;

    private final BenchException reusedEx = new BenchException(true);


    @Benchmark
    public int errorCode() {
        return returnErrorCode(depth);
    }


    @Benchmark
    public int exceptionWithStackTrace() {
        try {
            return throwAtDepth(depth, true);
        } catch (BenchException e) {
            return -1;
        }
    }


    @Benchmark
    public int exceptionWithoutStackTrace() {
        try {
            return throwAtDepth(depth, false);
        } catch (BenchException e) {
            return -1;
        }
    }

    @Benchmark
    public int reusedExceptionThrow() {
        try {
            return throwReusedAtDepth(depth);
        } catch (BenchException e) {
            return -1;
        }
    }


    public int returnErrorCode(int depth) {
        if (depth == 0) {
            return -1;
        } else {
            return returnErrorCode(depth - 1);
        }
    }


    public int throwAtDepth(int depth, boolean stacktrace) throws BenchException {
        if (depth > 0) {
            return throwAtDepth(depth - 1, stacktrace);
        }
        throw new BenchException(stacktrace);
    }


    static class BenchException extends RuntimeException {

        public BenchException(boolean stacktrace) {
            super(null, null, true, stacktrace);
        }
    }

    public int throwReusedAtDepth(int depth) throws BenchException {
        if (depth > 0) {
            return throwReusedAtDepth(depth - 1);
        }
        throw reusedEx;
    }
}
