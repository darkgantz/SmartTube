package com.liskovsoft.smartyoutubetv2.common.misc;

import android.content.Context;

import com.liskovsoft.sharedutils.helpers.Helpers;

/**
 * Decides whether the app runs with the phone (touch) interface instead of the TV (Leanback) one.
 */
public class MobileUiHelper {
    private static Boolean sIsMobileUi;

    /**
     * True on touch devices that are not Android TV (phones, tablets, Chromebooks).
     */
    public static boolean isMobileUi(Context context) {
        if (sIsMobileUi == null) {
            if (context == null) {
                return false;
            }

            sIsMobileUi = !Helpers.isAndroidTV(context) && Helpers.isTouchSupported(context);
        }

        return sIsMobileUi;
    }
}
