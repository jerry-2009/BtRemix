package com.Fusion.Btremix.driver;

import com.Fusion.Btremix.driver.IDriverReply;

oneway interface IDriverService {
    void terminate();
    void execute(boolean load, in byte[] input, IDriverReply reply);
}
