package com.prism.samples;

public final class GentlePong implements java.util.function.BiFunction<String,Object,Object> {
    @Override public Object apply(String event,Object value) {
        if ("game.pong.serveSpeed".equals(event)) return 3.0;
        return null;
    }
}
