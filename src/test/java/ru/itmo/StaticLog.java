package ru.itmo;

/**
 * Журнал вызовов методов тестовых классов. Тестовые классы очищают его в конструкторе.
 */
public final class StaticLog {
    public static final StringBuilder LOG = new StringBuilder();

    private StaticLog() {
    }
}
