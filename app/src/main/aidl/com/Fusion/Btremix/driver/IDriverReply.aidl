package com.Fusion.Btremix.driver;

oneway interface IDriverReply {
    void complete(String error, String message, boolean recoverable, in byte[] output);
}
