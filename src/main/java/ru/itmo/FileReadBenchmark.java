package ru.itmo;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Threads(1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g", "-XX:+UseG1GC"})
@Warmup(iterations = 4, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@State(Scope.Thread)
public class FileReadBenchmark {
    @Param({"4096", "65536", "1048576", "16777216"})
    public int sizeBytes;

    private Path path;
    private File file;

    @Setup(Level.Trial)
    public void createFile() throws IOException {
        byte[] contents = new byte[sizeBytes];
        new SplittableRandom(42).nextBytes(contents);
        path = Files.createTempFile("jmh-file-read-", ".bin");
        Files.write(path, contents);
        file = path.toFile();
    }

    @TearDown(Level.Trial)
    public void deleteFile() throws IOException {
        Files.deleteIfExists(path);
    }

    @Benchmark
    public byte[] fileInputStream() throws IOException {
        byte[] contents = new byte[Math.toIntExact(file.length())];
        try (FileInputStream input = new FileInputStream(file)) {
            if (input.readNBytes(contents, 0, contents.length) != contents.length) {
                throw new EOFException("File ended before its expected size");
            }
        }
        return contents;
    }

    @Benchmark
    public byte[] filesReadAllBytes() throws IOException {
        return Files.readAllBytes(path);
    }

    @Benchmark
    public byte[] commonsFileUtils() throws IOException {
        return FileUtils.readFileToByteArray(file);
    }

    @Benchmark
    public byte[] commonsIoUtils() throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            return IOUtils.toByteArray(input);
        }
    }

    @Benchmark
    public byte[] guavaFiles() throws IOException {
        return com.google.common.io.Files.toByteArray(file);
    }
}
