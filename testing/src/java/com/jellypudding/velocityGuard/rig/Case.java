package com.jellypudding.velocityGuard.rig;

record Case(String name, Body body) {

    @FunctionalInterface
    interface Body {
        void play(Run run) throws Exception;
    }

    static Case of(String name, Body body) {
        return new Case(name, body);
    }
}
