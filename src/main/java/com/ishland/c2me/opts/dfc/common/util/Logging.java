package com.ishland.c2me.opts.dfc.common.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class Logging {

    private static final Logger LOG = LogManager.getLogger("C2ME-DFVM");

    public static Logger logger() {
        return LOG;
    }
}
