package com.zfdang.jsmth_android.services;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.WorkRequest;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.zfdang.SMTHApplication;
import com.zfdang.jsmth_android.Settings;
import com.zfdang.jsmth_android.WebviewCookieHandler;
import com.zfdang.jsmth_android.newsmth.SMTHHelper;
import com.zfdang.jsmth_android.newsmth.UserInfo;
import com.zfdang.jsmth_android.newsmth.UserStatus;

import java.util.concurrent.TimeUnit;

import io.reactivex.functions.Function;
import io.reactivex.observers.DisposableObserver;

public class MaintainUserStatusWorker extends Worker {

    public static final String REPEAT = "REPEAT";
    private static final String TAG = "MUSWorker";

    public static final String WORKER_ID=MaintainUserStatusWorker.class.getName();

    public MaintainUserStatusWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
//        Log.d(TAG, "doWork");

        // do the job here
        doWorkInternal();

        Data myData = getInputData();
        // schedule the next worker
        boolean repeat = myData.getBoolean(REPEAT, false);
        if (repeat) {
            enqueueNextWorker();
        }

        // return result
        return Result.success();
    }

    private void doWorkInternal() {
        // This describes what will happen when service is triggered
        // process here:
        // 1. get user status
        // 2.1 if it's not guest, go to step 3
        // 2.2 if login-with-guesture-verification is used, go to step 3; otherwise try to login;
        // 2.2.1 if login success, get user status (2.2.1.1) again. go to step 3
        // 2.2.2 if login failed, go to step 3
        // 3. check whether user status == SMTHApplication.activeUser
        // 3.1 if they are same, just return SMTHApplication.activeUser
        // 3.2 if not, get real face URL
        // 4. if user status is a different user, send notification to receiver to update navigationView

        final SMTHHelper helper = SMTHHelper.getInstance();

        //Log.d(TAG, "1.0 get current UserStatus from remote");
        helper.wService.queryActiveUserStatus()
                .onErrorReturn(error -> {
                    // ajax_session.json answers 403 HTML ("IP已被封禁") or 500 while the
                    // nForum session cookie is still valid. Let the next stage check /nForum/.
                    Log.w(TAG, "ajax_session failed: " + error.getClass().getSimpleName());
                    return new UserStatus();
                })
                .map(new Function<UserStatus, UserStatus>() {
            @Override
            public UserStatus apply(UserStatus userStatus) throws Exception {
//                Log.d(TAG, "2.0 " + userStatus.toString());
                // create a dummy userStatus if it is null
                if (userStatus == null) {
                    userStatus = new UserStatus();
                }

                // ajax_session may return 403 or guest even with a valid nForum session.
                // Check /nForum/ directly to read the authoritative viewer id or confirm expiry.
                if (userStatus.getId() == null || TextUtils.equals(userStatus.getId(), "guest")) {
                    userStatus = queryNForumPageStatus(helper);
                }
                return userStatus;
            }
        }).map(new Function<UserStatus, UserStatus>() {
            @Override
            public UserStatus apply(UserStatus userStatus) throws Exception {
                //Log.d(TAG, "3.0 call: " + userStatus.toString());
                if (!TextUtils.equals(userStatus.getId(), "guest")) {
                    // valid user
                    String cachedFaceUrl = null;
                    if (SMTHApplication.activeUser != null && TextUtils.equals(userStatus.getId(), SMTHApplication.activeUser.getId())) {
                        cachedFaceUrl = SMTHApplication.activeUser.getFace_url();
                    }
                    if (cachedFaceUrl == null || cachedFaceUrl.isEmpty()) {
                        cachedFaceUrl = Settings.getInstance().getFaceURL();
                    }

                    if (cachedFaceUrl != null && !cachedFaceUrl.isEmpty()) {
                        userStatus.setFace_url(cachedFaceUrl);
                    } else {
                        // get correct faceURL from remote
                        try {
                            UserInfo userInfo = helper.wService.queryUserInformation(userStatus.getId()).blockingFirst();
                            if (userInfo != null && userInfo.getFace_url() != null && !userInfo.getFace_url().isEmpty()) {
                                userStatus.setFace_url(userInfo.getFace_url());
                                Settings.getInstance().setFaceURL(userInfo.getFace_url());
                            }
                        } catch (Exception faceError) {
                            Log.w(TAG, "face lookup skipped: " + faceError.getClass().getSimpleName());
                        }
                    }
                } else {
                    //Log.d(TAG, "call: 3.3 " + "invalid logined user");
                }
                return userStatus;
            }
        }).subscribe(new DisposableObserver<UserStatus>() {
            @Override
            public void onNext(UserStatus userStatus) {
                //Log.d(TAG, "4.0 onNext: " + userStatus.toString());
                // cache user if necessary, so we don't have to query User avatar url again in the future
                boolean updateUserIcon = false;
                if (!TextUtils.equals(userStatus.getId(), SMTHApplication.displayedUserId)) {
                    // active user is null, or active user is different with userstatus, update the icon
                    // Log.d(TAG, "onNext: " + "4.1 cache userStatus as activeUser");
                    updateUserIcon = true;
                } else if (userStatus.getFace_url() != null && !userStatus.getFace_url().isEmpty()
                        && (SMTHApplication.activeUser == null || !TextUtils.equals(userStatus.getFace_url(), SMTHApplication.activeUser.getFace_url()))) {
                    updateUserIcon = true;
                }
                SMTHApplication.activeUser = userStatus;

                String message = "";
                if (SMTHApplication.isValidUser()) {
                    // get message if user is valid user
                    message = getNotificationMessage(SMTHApplication.activeUser);
                } else {
                    boolean wasOnline = Settings.getInstance().isUserOnline();
                    if (wasOnline) {
                        Settings.getInstance().setUserOnline(false);
                    }
                    if (wasOnline || WebviewCookieHandler.readLoginUserId() != null) {
                        WebviewCookieHandler.clearLoginCookies();
                    }
                    if (updateUserIcon == true) {
                        // not a valid user, but updateUserIcon is true, means login status has lost
                        message = SMTHApplication.NOTIFICATION_LOGIN_LOST;
                    }
                }

                UserStatusReceiver receiver = SMTHApplication.mUserStatusReceiver;
                // send notification: 1. new message 2. new activeUser to update Sidebar status
                if ((updateUserIcon || message.length() > 0) && receiver != null) {
                    //Log.d(TAG, "4.2 cached user, valid message, valid receiver, send message");
                    Bundle bundle = new Bundle();
                    if (message.length() > 0) {
                        bundle.putString(SMTHApplication.SERVICE_NOTIFICATION_MESSAGE, message);
                    }
                    // Here we call send passing a resultCode and the bundle of extras
                    receiver.send(Activity.RESULT_OK, bundle);
                }
            }

            @Override
            public void onError(Throwable e) {
                Log.e(TAG, "onError: " + Log.getStackTraceString(e));
            }

            @Override
            public void onComplete() {
            }
        });
    }

    private static UserStatus queryNForumPageStatus(SMTHHelper helper) {
        // m.newsmth.net is a separate SPA session now, and ajax_session.json often returns 403.
        // Check /nForum/ directly: a logged-in page carries #u_login_out[data-viewer], while a
        // guest/expired session renders #u_login_form or #f_login.
        okhttp3.Request request = new okhttp3.Request.Builder()
                .url("https://www.newsmth.net/nForum/")
                .header("Cache-Control", "no-cache")
                .build();
        try (okhttp3.Response response = helper.mHttpClient.newCall(request).execute()) {
            if (response.isSuccessful() && response.body() != null) {
                String html = response.body().string();
                String viewer = parseNForumViewer(html);
                if (viewer != null) {
                    UserStatus status = new UserStatus();
                    status.setId(viewer);
                    status.setIs_login(true);
                    return status;
                }
                if (isNForumSessionExpired(html)) {
                    UserStatus guest = new UserStatus();
                    guest.setId("guest");
                    guest.setIs_login(false);
                    return guest;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "nForum session check failed: " + e.getClass().getSimpleName());
        }
        return fallbackUserStatus();
    }

    private static UserStatus fallbackUserStatus() {
        UserStatus cookieStatus = userStatusFromCookie();
        if (!TextUtils.equals(cookieStatus.getId(), "guest")) {
            return cookieStatus;
        }
        if (SMTHApplication.isValidUser() && Settings.getInstance().isUserOnline()) {
            return SMTHApplication.activeUser;
        }
        return cookieStatus;
    }

    static String parseNForumViewer(String html) {
        if (html == null || html.isEmpty()) {
            return null;
        }
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(html);
        org.jsoup.nodes.Element logout = doc.getElementById("u_login_out");
        if (logout != null) {
            String viewer = logout.attr("data-viewer").trim();
            if (!viewer.isEmpty() && !"guest".equalsIgnoreCase(viewer)) {
                return viewer;
            }
        }
        org.jsoup.nodes.Element body = doc.body();
        if (body != null) {
            String viewer = body.attr("data-viewer").trim();
            if (!viewer.isEmpty() && !"guest".equalsIgnoreCase(viewer)) {
                return viewer;
            }
        }
        return null;
    }

    static boolean isNForumSessionExpired(String html) {
        if (html == null || html.isEmpty()) {
            return false;
        }
        if (html.contains("id=\"u_login_out\"") || html.contains("id='u_login_out'")) {
            return false;
        }
        return html.contains("id=\"u_login_form\"") || html.contains("id=\"f_login\"");
    }

    private static UserStatus userStatusFromCookie() {
        UserStatus status = new UserStatus();
        String cookieId = WebviewCookieHandler.readLoginUserId();
        if (cookieId != null) {
            status.setId(cookieId);
            status.setIs_login(true);
        } else {
            status.setId("guest");
            status.setIs_login(false);
        }
        return status;
    }

    public String getNotificationMessage(UserStatus userStatus) {
        String message = "";
        Settings settings = Settings.getInstance();
        if (userStatus.hasNewMail() && settings.isNotificationMail()) {
            message = SMTHApplication.NOTIFICATION_NEW_MAIL + "  ";
        }
        if (userStatus.hasNewLike() && settings.isNotificationLike()) {
            message += SMTHApplication.NOTIFICATION_NEW_LIKE + "  ";
        }
        if (userStatus.hasNewAt() && settings.isNotificationAt()) {
            message += SMTHApplication.NOTIFICATION_NEW_AT + "  ";
        }
        if (userStatus.hasNewReply() && settings.isNotificationReply()) {
            message += SMTHApplication.NOTIFICATION_NEW_REPLY + "  ";
        }
        //Log.d(TAG, message);
        return message;
    }

    private void enqueueNextWorker() {
        Data.Builder inputData = new Data.Builder();
        inputData.putBoolean(MaintainUserStatusWorker.REPEAT, true);
        OneTimeWorkRequest userStatusWorkRequest =
                new OneTimeWorkRequest.Builder(MaintainUserStatusWorker.class)
                        .setInitialDelay(SMTHApplication.INTERVAL_TO_CHECK_MESSAGE, TimeUnit.MINUTES)
                        .setInputData(inputData.build())
                        .build();
        WorkManager.getInstance(getApplicationContext()).enqueueUniqueWork(WORKER_ID, ExistingWorkPolicy.KEEP,userStatusWorkRequest);
    }
}
