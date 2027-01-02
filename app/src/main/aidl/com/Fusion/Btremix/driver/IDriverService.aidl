package com.Fusion.Btremix.driver;

import com.Fusion.Btremix.driver.IDriverReply;

oneway interface IDriverService {
    void openSession(long sessionId, in byte[] bundle, IDriverReply reply);
    void execute(long sessionId, in byte[] input, IDriverReply reply);
    void closeSession(long sessionId);
    void terminate();
}
