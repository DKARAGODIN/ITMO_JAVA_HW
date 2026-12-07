package ru.itmo;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class JsonBenchmark {

    @Param({"1", "123456789"})
    int id;

    @Param({"ACK", "NAK"})
    String response;

    private Gson gson;
    private ObjectMapper mapper;
    private Message message;

    @Setup
    public void setup() {
        gson = new Gson();
        mapper = new ObjectMapper();
        message = new Message(id, ResponseType.valueOf(response));
    }

    @Benchmark
    public String gson() {
        return gson.toJson(message);
    }

    @Benchmark
    public String jackson() throws JsonProcessingException {
        return mapper.writeValueAsString(message);
    }

    @Benchmark
    public String manual() {
        return "{\"id\":" + message.getId() + ",\"response\":\"" + message.getResponse() + "\"}";
    }

    @Benchmark
    public String manualBuilder() {
        StringBuilder builder = new StringBuilder();
        builder.append("{\"id\":");
        builder.append(message.getId());
        builder.append(",\"response\":\"");
        builder.append(message.getResponse());
        builder.append("\"}");

        return builder.toString();
    }
}