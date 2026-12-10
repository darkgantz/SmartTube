package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.cast;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.bumptech.glide.Glide;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.liskovsoft.smartyoutubetv2.common.cast.CastDevice;
import com.liskovsoft.smartyoutubetv2.common.cast.CastManager;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.List;

/**
 * Phone UI for casting: the cast icon, the TV picker and the "playing on the TV" controller bar.
 * One instance per activity: call {@link #onStart()} / {@link #onStop()}.
 */
public class CastUi {
    private final Activity mActivity;
    private final CastManager mManager;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ImageButton mButton;
    private final View mController;
    private BottomSheetDialog mPicker;
    private boolean mIsSeeking;

    private final Runnable mListener = this::update;
    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            mHandler.postDelayed(this, 500);
        }
    };

    /**
     * @param button     the cast icon in the top bar
     * @param controller the included mobile_cast_controller layout, or null
     */
    public CastUi(Activity activity, ImageButton button, View controller) {
        mActivity = activity;
        mManager = CastManager.instance(activity);
        mButton = button;
        mController = controller;

        mButton.setOnClickListener(v -> showPicker());

        if (mController != null) {
            mController.findViewById(R.id.mobile_cast_panel).setOnClickListener(v -> showPicker());
            mController.findViewById(R.id.mobile_cast_toggle).setOnClickListener(v -> mManager.togglePlay());
            mController.findViewById(R.id.mobile_cast_next).setOnClickListener(v -> mManager.next());
            SeekBar seek = mController.findViewById(R.id.mobile_cast_seek);
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                    mIsSeeking = true;
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    mIsSeeking = false;
                    mManager.seekTo(seekBar.getProgress());
                }
            });
        }
    }

    public void onStart() {
        mManager.addListener(mListener);
        update();
        mHandler.post(mTick);
    }

    public void onStop() {
        mManager.removeListener(mListener);
        mHandler.removeCallbacks(mTick);
        if (mPicker != null) {
            mPicker.dismiss();
            mPicker = null;
        }
    }

    /**
     * Whether taps on videos should go to the TV.
     */
    public boolean isCasting() {
        return mManager.isConnected();
    }

    // ---------------- Icon + controller ----------------

    private void update() {
        CastManager.State state = mManager.getState();
        int color = ContextCompat.getColor(mActivity, state == CastManager.State.DISCONNECTED ? R.color.mobile_on_background : R.color.mobile_primary);
        mButton.setImageResource(state == CastManager.State.CONNECTED ? R.drawable.mobile_ic_cast_connected : R.drawable.mobile_ic_cast);
        mButton.setImageTintList(ColorStateList.valueOf(color));
        mButton.setAlpha(state == CastManager.State.CONNECTING ? 0.5f : 1f);

        updateController();

        if (mPicker != null && mPicker.isShowing()) {
            fillPicker(mPicker);
        }
    }

    private void updateController() {
        if (mController == null) {
            return;
        }

        if (!mManager.isConnected()) {
            mController.setVisibility(View.GONE);
            return;
        }

        mController.setVisibility(View.VISIBLE);
        CastDevice device = mManager.getDevice();
        String deviceName = device != null ? device.name : "";
        TextView title = mController.findViewById(R.id.mobile_cast_title);
        TextView subtitle = mController.findViewById(R.id.mobile_cast_subtitle);
        ImageView art = mController.findViewById(R.id.mobile_cast_art);
        ImageButton toggle = mController.findViewById(R.id.mobile_cast_toggle);
        View next = mController.findViewById(R.id.mobile_cast_next);
        ProgressBar loading = mController.findViewById(R.id.mobile_cast_loading);
        SeekBar seek = mController.findViewById(R.id.mobile_cast_seek);

        boolean hasVideo = mManager.hasVideo();
        String videoTitle = mManager.getTitle();
        title.setText(hasVideo ? (videoTitle != null ? videoTitle : "…") : mActivity.getString(R.string.cast_pick_video));
        subtitle.setText(mActivity.getString(R.string.cast_on, deviceName));

        Object tag = art.getTag();
        String videoId = mManager.getVideoId();
        if (videoId == null) {
            if (tag != null) {
                Glide.with(art).clear(art);
                art.setImageResource(R.drawable.mobile_ic_tv);
                art.setTag(null);
            }
        } else if (!videoId.equals(tag)) {
            Glide.with(art).load("https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg").into(art);
            art.setTag(videoId);
        }

        int playerState = mManager.getPlayerState();
        boolean buffering = hasVideo && playerState == CastManager.PLAYER_BUFFERING;
        loading.setVisibility(buffering ? View.VISIBLE : View.GONE);
        toggle.setVisibility(hasVideo && !buffering ? View.VISIBLE : View.GONE);
        next.setVisibility(hasVideo ? View.VISIBLE : View.GONE);
        seek.setVisibility(hasVideo ? View.VISIBLE : View.INVISIBLE);
        toggle.setImageResource(playerState == CastManager.PLAYER_PLAYING ? R.drawable.mobile_ic_pause : R.drawable.mobile_ic_play);

        updateProgress();
    }

    private void updateProgress() {
        if (mController == null || mIsSeeking || !mManager.hasVideo()) {
            return;
        }

        SeekBar seek = mController.findViewById(R.id.mobile_cast_seek);
        long duration = mManager.getDurationMs();
        seek.setMax((int) Math.max(duration, 1));
        seek.setProgress((int) mManager.getPositionMs());
    }

    // ---------------- Picker ----------------

    private void showPicker() {
        BottomSheetDialog dialog = new BottomSheetDialog(mActivity);
        View content = LayoutInflater.from(mActivity).inflate(R.layout.mobile_cast_sheet, null);
        dialog.setContentView(content);
        dialog.setOnDismissListener(d -> {
            if (mPicker == d) {
                mPicker = null;
            }
        });
        // Dark sheet background (the default one is white)
        dialog.setOnShowListener(d -> {
            FrameLayout sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet != null) {
                sheet.setBackgroundColor(ContextCompat.getColor(mActivity, R.color.mobile_surface));
            }
        });

        content.findViewById(R.id.mobile_cast_sheet_code).setOnClickListener(v -> {
            dialog.dismiss();
            showCodeDialog();
        });
        content.findViewById(R.id.mobile_cast_sheet_disconnect).setOnClickListener(v -> {
            mManager.disconnect();
            dialog.dismiss();
        });
        content.findViewById(R.id.mobile_cast_sheet_stop).setOnClickListener(v -> {
            mManager.stopVideo();
            dialog.dismiss();
        });

        mPicker = dialog;
        fillPicker(dialog);
        dialog.show();

        if (!mManager.isConnected()) {
            mManager.search();
        }
    }

    private void fillPicker(BottomSheetDialog dialog) {
        TextView title = dialog.findViewById(R.id.mobile_cast_sheet_title);
        View connected = dialog.findViewById(R.id.mobile_cast_sheet_connected);
        View searching = dialog.findViewById(R.id.mobile_cast_sheet_searching);
        View empty = dialog.findViewById(R.id.mobile_cast_sheet_empty);
        View code = dialog.findViewById(R.id.mobile_cast_sheet_code);
        LinearLayout list = dialog.findViewById(R.id.mobile_cast_sheet_devices);

        if (title == null || list == null) {
            return;
        }

        boolean isConnected = mManager.isConnected();
        CastDevice current = mManager.getDevice();

        if (isConnected && current != null) {
            title.setText(mActivity.getString(R.string.cast_connected_to, current.name));
            connected.setVisibility(View.VISIBLE);
            dialog.findViewById(R.id.mobile_cast_sheet_stop).setVisibility(mManager.hasVideo() ? View.VISIBLE : View.GONE);
            searching.setVisibility(View.GONE);
            empty.setVisibility(View.GONE);
            code.setVisibility(View.GONE);
            list.removeAllViews();
            return;
        }

        title.setText(R.string.cast_to);
        connected.setVisibility(View.GONE);
        code.setVisibility(View.VISIBLE);
        searching.setVisibility(mManager.isSearching() ? View.VISIBLE : View.GONE);

        List<CastDevice> devices = mManager.getDevices();
        empty.setVisibility(devices.isEmpty() && !mManager.isSearching() ? View.VISIBLE : View.GONE);

        list.removeAllViews();
        boolean connecting = mManager.getState() == CastManager.State.CONNECTING;

        for (CastDevice device : devices) {
            View row = LayoutInflater.from(mActivity).inflate(R.layout.mobile_item_cast_device, list, false);
            ((TextView) row.findViewById(R.id.mobile_cast_device_name)).setText(device.name);
            ((TextView) row.findViewById(R.id.mobile_cast_device_status)).setText(
                    device.isOnNetwork() ? R.string.cast_on_network : R.string.cast_linked);
            ((ImageView) row.findViewById(R.id.mobile_cast_device_icon)).setImageTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(mActivity, device.isOnNetwork() ? R.color.mobile_primary : R.color.mobile_secondary_text)));

            boolean isThisConnecting = connecting && current != null && current.id.equals(device.id);
            row.findViewById(R.id.mobile_cast_device_progress).setVisibility(isThisConnecting ? View.VISIBLE : View.GONE);
            if (isThisConnecting) {
                ((TextView) row.findViewById(R.id.mobile_cast_device_status)).setText(R.string.cast_connecting);
            }

            row.setOnClickListener(v -> {
                if (!connecting) {
                    mManager.connect(device);
                }
            });

            if (!device.isOnNetwork()) {
                row.setOnLongClickListener(v -> {
                    new MaterialAlertDialogBuilder(mActivity)
                            .setTitle(mActivity.getString(R.string.cast_forget_title, device.name))
                            .setPositiveButton(R.string.cast_forget, (d, w) -> mManager.forget(device))
                            .setNegativeButton(R.string.cast_cancel, null)
                            .show();
                    return true;
                });
            }

            list.addView(row);
        }
    }

    private void showCodeDialog() {
        int padding = (int) (24 * mActivity.getResources().getDisplayMetrics().density);
        LinearLayout layout = new LinearLayout(mActivity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(padding, padding / 2, padding, 0);

        TextView help = new TextView(mActivity);
        help.setText(R.string.cast_code_help);
        help.setTextColor(ContextCompat.getColor(mActivity, R.color.mobile_secondary_text));
        layout.addView(help);

        EditText input = new EditText(mActivity);
        input.setHint(R.string.cast_code_hint);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setLetterSpacing(0.1f);
        layout.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new MaterialAlertDialogBuilder(mActivity)
                .setTitle(R.string.cast_link_with_code)
                .setView(layout)
                .setPositiveButton(R.string.cast_link, (d, w) -> {
                    String code = input.getText().toString().replaceAll("[^0-9]", "");
                    if (!code.isEmpty()) {
                        mManager.connectWithCode(code);
                    }
                })
                .setNegativeButton(R.string.cast_cancel, null)
                .show();
        input.requestFocus();
    }
}
