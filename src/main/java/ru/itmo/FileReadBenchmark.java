package ru.itmo;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
@Threads(1)
@State(Scope.Benchmark)
public class FileReadBenchmark {
    @Param({"1024", "65536", "1048576", "16777216"})
    private int fileSize;

    private Path file;

    @Setup(Level.Trial)
    public void setUp() throws IOException {
        file = Files.createTempFile("jmh-file-read-", ".bin");
        byte[] expected = new byte[fileSize];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) i;
        }
        Files.write(file, expected);

        verifyContent("Files.readAllBytes", expected, readWithNioFiles());
        verifyContent("FileInputStream.readAllBytes", expected, readWithFileInputStream());
        verifyContent("FileUtils.readFileToByteArray", expected, readWithCommonsFileUtils());
        verifyContent("IOUtils.toByteArray", expected, readWithCommonsIoUtils());
        verifyContent("Guava Files.toByteArray", expected, readWithGuavaFiles());
    }

    @TearDown(Level.Trial)
    public void tearDown() throws IOException {
        Files.deleteIfExists(file);
    }

    @Benchmark
    public byte[] readWithNioFiles() throws IOException {
        return Files.readAllBytes(file);
    }

    @Benchmark
    public byte[] readWithFileInputStream() throws IOException {
        try (FileInputStream inputStream = new FileInputStream(file.toFile())) {
            return inputStream.readAllBytes();
        }
    }

    @Benchmark
    public byte[] readWithCommonsFileUtils() throws IOException {
        return FileUtils.readFileToByteArray(file.toFile());
    }

    @Benchmark
    public byte[] readWithCommonsIoUtils() throws IOException {
        try (FileInputStream inputStream = new FileInputStream(file.toFile())) {
            return IOUtils.toByteArray(inputStream);
        }
    }

    @Benchmark
    public byte[] readWithGuavaFiles() throws IOException {
        return com.google.common.io.Files.toByteArray(file.toFile());
    }

    private static void verifyContent(String methodName, byte[] expected, byte[] actual) {
        if (!Arrays.equals(expected, actual)) {
            throw new IllegalStateException(methodName + " returned different file content");
        }
    }
}
