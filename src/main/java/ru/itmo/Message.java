package ru.itmo;

public class Message {

    private final int id;
    private final ResponseType response;

    public Message(int id, ResponseType response) {
        this.id = id;
        this.response = response;
    }

    public int getId() {
        return id;
    }

    public ResponseType getResponse() {
        return response;
    }
}
