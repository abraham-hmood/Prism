package com.prism.samples;

public final class QuietArcade implements java.util.function.BiFunction<String,Object,Object> {
    @Override public Object apply(String event,Object value) {
        if (event.startsWith("game.music.") && value instanceof short[]) {
            return new short[((short[])value).length];
        }
        return null;
    }
}
