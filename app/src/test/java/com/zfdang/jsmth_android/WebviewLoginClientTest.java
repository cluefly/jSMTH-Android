package com.zfdang.jsmth_android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WebviewLoginClientTest {

    @Test
    public void recognizesNForumMainpageRedirect() {
        assertTrue(WebviewLoginClient.isLoginReturnUrl("https://www.newsmth.net/nForum/#!mainpage"));
        assertTrue(WebviewLoginClient.isLoginReturnUrl("https://m.newsmth.net/index?m=0108"));
    }

    @Test
    public void ignoresLoginPageAndOtherUrls() {
        assertFalse(WebviewLoginClient.isLoginReturnUrl(WebviewLoginClient.LOGIN_URL));
        assertFalse(WebviewLoginClient.isLoginReturnUrl("https://m.newsmth.net/index"));
        assertFalse(WebviewLoginClient.isLoginReturnUrl("javascript:void(0)"));
        assertFalse(WebviewLoginClient.isLoginReturnUrl(null));
    }

    @Test
    public void parsesJsViewerResults() {
        assertEquals("mozilla", WebviewLoginClient.parseJsViewerResult("\"mozilla\""));
        assertEquals("__LOGGED_IN__", WebviewLoginClient.parseJsViewerResult("\"__LOGGED_IN__\""));
        assertNull(WebviewLoginClient.parseJsViewerResult("\"\""));
        assertNull(WebviewLoginClient.parseJsViewerResult("\"guest\""));
        assertNull(WebviewLoginClient.parseJsViewerResult("null"));
        assertNull(WebviewLoginClient.parseJsViewerResult(null));
    }
}
