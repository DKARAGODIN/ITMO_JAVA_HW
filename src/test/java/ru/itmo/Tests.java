package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class Tests {

    @Test
    void testJackson() throws Exception {
        JsonBenchmark b = new JsonBenchmark();
        b.id = 123456789;
        b.response = "ACK";
        b.setup();

        String expected = "{\"id\":123456789,\"response\":\"ACK\"}";

        assertEquals(expected, b.jackson());
    }

    @Test
    void testManual() {
        JsonBenchmark b = new JsonBenchmark();
        b.id = 123456789;
        b.response = "ACK";
        b.setup();

        String expected = "{\"id\":123456789,\"response\":\"ACK\"}";

        assertEquals(expected, b.manual());
    }

    @Test
    void testGson() {
        JsonBenchmark b = new JsonBenchmark();
        b.id = 123456789;
        b.response = "ACK";
        b.setup();

        String expected = "{\"id\":123456789,\"response\":\"ACK\"}";

        assertEquals(expected, b.gson());
    }

    @Test
    void testManualBuilder() {
        JsonBenchmark b = new JsonBenchmark();
        b.id = 123456789;
        b.response = "ACK";
        b.setup();

        String expected = "{\"id\":123456789,\"response\":\"ACK\"}";

        assertEquals(expected, b.manualBuilder());
    }
}
