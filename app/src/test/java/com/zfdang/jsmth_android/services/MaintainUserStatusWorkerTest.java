package com.zfdang.jsmth_android.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MaintainUserStatusWorkerTest {

    @Test
    public void detectsExpiredSessionFromNForumLoginForm() {
        String guestHome = "<section id=\"u_login\"><form action=\"/nForum/login\" method=\"post\" id=\"u_login_form\">"
                + "<input name=\"id\"><input type=\"password\" name=\"passwd\"></form></section>";
        assertTrue(MaintainUserStatusWorker.isNForumSessionExpired(guestHome));
        String guestIndex = "<form id=\"f_login\" method=\"post\" action=\"/nForum/login\"></form>";
        assertTrue(MaintainUserStatusWorker.isNForumSessionExpired(guestIndex));
    }

    @Test
    public void treatsLoggedInNForumPageAsValid() {
        String loggedIn = "<a id=\"u_login_out\" data-viewer=\"mozilla\" href=\"/nForum/logout\">注销</a>";
        assertFalse(MaintainUserStatusWorker.isNForumSessionExpired(loggedIn));
        assertEquals("mozilla", MaintainUserStatusWorker.parseNForumViewer(loggedIn));
        assertNull(MaintainUserStatusWorker.parseNForumViewer("<a id=\"u_login_out\" data-viewer=\"guest\"></a>"));
        assertNull(MaintainUserStatusWorker.parseNForumViewer("<form id=\"u_login_form\"></form>"));
    }

    @Test
    public void treatsErrorOrEmptyHtmlAsInconclusive() {
        assertFalse(MaintainUserStatusWorker.isNForumSessionExpired(null));
        assertFalse(MaintainUserStatusWorker.isNForumSessionExpired(""));
        assertFalse(MaintainUserStatusWorker.isNForumSessionExpired("<title>水木社区-IP已被封禁</title>"));
        assertFalse(MaintainUserStatusWorker.isNForumSessionExpired("<html><body>502 Bad Gateway</body></html>"));
    }
}
