package com.Fusion.Btremix.driver;

oneway interface IDriverReply {
    void complete(String error, in byte[] output);
}
