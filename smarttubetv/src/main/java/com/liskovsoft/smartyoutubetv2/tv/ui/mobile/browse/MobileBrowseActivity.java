package com.liskovsoft.smartyoutubetv2.tv.ui.mobile.browse;

import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.tabs.TabLayout;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SettingsGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.errors.ErrorFragmentData;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.SearchPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.BrowseView;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.LeanbackActivity;
import com.liskovsoft.smartyoutubetv2.tv.ui.mobile.common.RowsAdapter;
import com.liskovsoft.smartyoutubetv2.tv.ui.mobile.common.SettingsListAdapter;
import com.liskovsoft.smartyoutubetv2.tv.ui.mobile.common.VideoListAdapter;
import com.liskovsoft.smartyoutubetv2.tv.ui.mobile.offline.MobileDownloadsActivity;
import com.liskovsoft.smartyoutubetv2.common.cast.CastManager;
import com.liskovsoft.smartyoutubetv2.tv.ui.mobile.cast.CastUi;

import java.util.ArrayList;
import java.util.List;

/**
 * Main screen of the phone interface: section tabs on top and a touch friendly feed below.<br/>
 * Implements the same {@link BrowseView} as the TV BrowseFragment, so all the logic stays in {@link BrowsePresenter}.
 */
public class MobileBrowseActivity extends LeanbackActivity implements BrowseView {
    private static final int FEED_CARD_MIN_WIDTH_DP = 340;
    private static final int SHORT_CARD_MIN_WIDTH_DP = 170;
    private static final int MODE_NONE = -1;

    private final List<BrowseSection> mSections = new ArrayList<>();
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private BrowsePresenter mPresenter;
    private TabLayout mTabs;
    private RecyclerView mContent;
    private RecyclerView mChannelStrip;
    private SwipeRefreshLayout mRefresh;
    private View mProgress;
    private View mErrorView;
    private TextView mErrorText;
    private Button mErrorAction;

    private int mMode = MODE_NONE;
    private int mCurrentSectionId = -1;
    private boolean mIgnoreTabEvents;
    private boolean mIsProgressShowing;
    private boolean mIsFirstResume = true;

    private VideoListAdapter mGridAdapter;
    private VideoListAdapter mChannelAdapter;
    private RowsAdapter mRowsAdapter;
    private SettingsListAdapter mSettingsAdapter;
    private CastUi mCastUi;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(null); // state is restored by the presenter

        setContentView(R.layout.mobile_activity_browse);

        mTabs = findViewById(R.id.mobile_section_tabs);
        mContent = findViewById(R.id.mobile_content);
        mChannelStrip = findViewById(R.id.mobile_channel_strip);
        mRefresh = findViewById(R.id.mobile_refresh);
        mProgress = findViewById(R.id.mobile_progress);
        mErrorView = findViewById(R.id.mobile_error);
        mErrorText = findViewById(R.id.mobile_error_text);
        mErrorAction = findViewById(R.id.mobile_error_action);

        mPresenter = BrowsePresenter.instance(this);
        mPresenter.setView(this);

        setupUi();

        mPresenter.onViewInitialized();
    }

    @Override
    protected void initTheme() {
        setTheme(R.style.Theme_SmartTube_Mobile);
    }

    @Override
    protected boolean isFullscreenModeSupported() {
        return false;
    }

    private void setupUi() {
        styleAppTitle();

        mCastUi = new CastUi(this, findViewById(R.id.mobile_cast_button), findViewById(R.id.mobile_cast_controller));

        findViewById(R.id.mobile_downloads_button).setVisibility(
                com.liskovsoft.smartyoutubetv2.common.offline.OfflineMusicManager.ENABLED ? View.VISIBLE : View.GONE);
        findViewById(R.id.mobile_downloads_button).setOnClickListener(v ->
                startActivity(new Intent(this, MobileDownloadsActivity.class)));
        findViewById(R.id.mobile_search_button).setOnClickListener(v -> SearchPresenter.instance(this).startSearch(null));

        mRefresh.setColorSchemeResources(R.color.mobile_primary);
        mRefresh.setProgressBackgroundColorSchemeResource(R.color.mobile_surface);
        mRefresh.setOnRefreshListener(() -> mPresenter.refresh(false));

        mChannelStrip.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));

        mTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                if (!mIgnoreTabEvents) {
                    onSectionTabSelected(tab);
                }
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
                if (mIgnoreTabEvents) {
                    return;
                }

                // Tap on the current section: go to the top, or refresh when already there
                if (mContent.canScrollVertically(-1)) {
                    mContent.smoothScrollToPosition(0);
                } else {
                    mPresenter.refresh(false);
                }
            }
        });
    }

    /**
     * DarkGantz Lab style: the "Gantz" part of the name in the accent color.
     */
    private void styleAppTitle() {
        TextView title = findViewById(R.id.mobile_app_title);
        String name = getString(R.string.app_name);
        int start = name.indexOf("Gantz");

        if (start == -1) {
            return;
        }

        SpannableString styled = new SpannableString(name);
        styled.setSpan(new ForegroundColorSpan(ContextCompat.getColor(this, R.color.mobile_primary)),
                start, start + "Gantz".length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        title.setText(styled);
    }

    // ---------------- Video callbacks ----------------

    /**
     * While connected to a TV, a tap on a video plays it there (like the YouTube app).
     */
    private boolean castIfConnected(Video item) {
        if (mCastUi == null || !mCastUi.isCasting() || item == null || item.videoId == null
                || item.isChannel() || item.isPlaylistAsChannel()) {
            return false;
        }

        CastManager.instance(this).cast(item.videoId, item.playlistId, item.playlistIndex, item.getTitle(), item.getAuthor());
        return true;
    }


    private final VideoListAdapter.Callback mVideoCallback = new VideoListAdapter.Callback() {
        @Override
        public void onItemClicked(Video item) {
            if (castIfConnected(item)) {
                return;
            }

            mPresenter.onVideoItemSelected(item);
            mPresenter.onVideoItemClicked(item);
        }

        @Override
        public void onItemLongClicked(Video item) {
            mPresenter.onVideoItemSelected(item);
            mPresenter.onVideoItemLongClicked(item);
        }

        @Override
        public void onNearEnd(Video lastItem) {
            mPresenter.onScrollEnd(lastItem);
        }
    };

    /**
     * Channel strip of the subscriptions "channels" layout: a tap shows the uploads of that channel.
     */
    private final VideoListAdapter.Callback mChannelCallback = new VideoListAdapter.Callback() {
        @Override
        public void onItemClicked(Video item) {
            if (MainUIData.instance(MobileBrowseActivity.this).isUploadsAutoLoadEnabled()) {
                mPresenter.onVideoItemSelected(item);
            } else {
                mPresenter.onVideoItemClicked(item);
            }
        }

        @Override
        public void onItemLongClicked(Video item) {
            mPresenter.onVideoItemLongClicked(item);
        }

        @Override
        public void onNearEnd(Video lastItem) {
            mPresenter.onScrollEnd(lastItem);
        }
    };

    // ---------------- Sections (tabs) ----------------

    @Override
    public void addSection(int index, BrowseSection section) {
        if (section == null) {
            return;
        }

        int existing = indexOfSection(section.getId());

        if (existing != -1 && (index == -1 || existing == index)) {
            return;
        }

        removeSection(section);

        int position = index < 0 || index > mSections.size() ? mSections.size() : index;
        mSections.add(position, section);

        TabLayout.Tab tab = mTabs.newTab().setText(section.getTitle()).setTag(section.getId());

        mIgnoreTabEvents = true;
        mTabs.addTab(tab, position, false);
        mIgnoreTabEvents = false;

        tab.view.setOnLongClickListener(v -> {
            mPresenter.onSectionLongPressed(section.getId());
            return true;
        });
    }

    @Override
    public void removeSection(BrowseSection section) {
        if (section == null) {
            return;
        }

        int index = indexOfSection(section.getId());

        if (index == -1) {
            return;
        }

        mSections.remove(index);

        mIgnoreTabEvents = true;
        mTabs.removeTabAt(index);
        mIgnoreTabEvents = false;
    }

    @Override
    public void removeAllSections() {
        mSections.clear();

        mIgnoreTabEvents = true;
        mTabs.removeAllTabs();
        mIgnoreTabEvents = false;
    }

    @Override
    public void selectSection(int index, boolean focusOnContent) {
        if (index < 0 || mSections.isEmpty()) {
            return;
        }

        if (index >= mSections.size()) {
            index = mSections.size() - 1;
        }

        TabLayout.Tab tab = mTabs.getTabAt(index);

        if (tab == null) {
            return;
        }

        if (mSections.get(index).getId() == mCurrentSectionId && mMode != MODE_NONE) {
            // Same section: just reload it
            if (!tab.isSelected()) {
                mIgnoreTabEvents = true;
                tab.select();
                mIgnoreTabEvents = false;
            }
            mPresenter.onSectionFocused(mCurrentSectionId);
        } else if (tab.isSelected()) {
            onSectionTabSelected(tab);
        } else {
            tab.select(); // fires onSectionTabSelected()
        }
    }

    private void onSectionTabSelected(TabLayout.Tab tab) {
        int index = tab.getPosition();

        if (index < 0 || index >= mSections.size()) {
            return;
        }

        BrowseSection section = mSections.get(index);
        mCurrentSectionId = section.getId();

        // The section may be picked by the app (boot section) before the tabs are laid out: bring it into view
        mTabs.post(() -> mTabs.setScrollPosition(index, 0f, true));

        switchMode(section);

        if (section.getType() != BrowseSection.TYPE_ERROR) {
            mPresenter.onSectionFocused(section.getId());
        }
    }

    private int indexOfSection(int sectionId) {
        for (int i = 0; i < mSections.size(); i++) {
            if (mSections.get(i).getId() == sectionId) {
                return i;
            }
        }

        return -1;
    }

    /**
     * Each section type gets a fresh, empty list (like the TV app creates a new fragment per section).
     */
    private void switchMode(BrowseSection section) {
        mMode = section.getType();

        hideError();
        mContent.scrollToPosition(0);
        mChannelStrip.setVisibility(View.GONE);
        mChannelStrip.setAdapter(null);
        mGridAdapter = null;
        mChannelAdapter = null;
        mRowsAdapter = null;
        mSettingsAdapter = null;

        switch (mMode) {
            case BrowseSection.TYPE_ROW:
                mRowsAdapter = new RowsAdapter(mVideoCallback);
                mContent.setLayoutManager(new LinearLayoutManager(this));
                mContent.setAdapter(mRowsAdapter);
                break;
            case BrowseSection.TYPE_SHORTS_GRID:
                mGridAdapter = new VideoListAdapter(VideoListAdapter.STYLE_SHORT, 0, mVideoCallback);
                mContent.setLayoutManager(new GridLayoutManager(this, getSpanCount()));
                mContent.setAdapter(mGridAdapter);
                break;
            case BrowseSection.TYPE_SETTINGS_GRID:
                mSettingsAdapter = new SettingsListAdapter();
                mContent.setLayoutManager(new LinearLayoutManager(this));
                mContent.setAdapter(mSettingsAdapter);
                break;
            case BrowseSection.TYPE_MULTI_GRID:
                mChannelAdapter = new VideoListAdapter(VideoListAdapter.STYLE_CHANNEL, 0, mChannelCallback);
                mChannelStrip.setAdapter(mChannelAdapter);
                mChannelStrip.setVisibility(View.VISIBLE);
                // fall through: uploads are shown in a regular feed
            case BrowseSection.TYPE_GRID:
            default:
                mGridAdapter = new VideoListAdapter(VideoListAdapter.STYLE_FEED, 0, mVideoCallback);
                mContent.setLayoutManager(new GridLayoutManager(this, getSpanCount()));
                mContent.setAdapter(mGridAdapter);
                break;
            case BrowseSection.TYPE_ERROR:
                mContent.setAdapter(null);
                if (section.getData() instanceof ErrorFragmentData) {
                    showError((ErrorFragmentData) section.getData());
                }
                break;
        }
    }

    private int getSpanCount() {
        Configuration config = getResources().getConfiguration();
        int minWidth = mMode == BrowseSection.TYPE_SHORTS_GRID ? SHORT_CARD_MIN_WIDTH_DP : FEED_CARD_MIN_WIDTH_DP;
        int minSpans = mMode == BrowseSection.TYPE_SHORTS_GRID ? 2 : 1;
        return Math.max(minSpans, config.screenWidthDp / minWidth);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);

        // Rotation: more columns in landscape and on tablets
        if (mContent.getLayoutManager() instanceof GridLayoutManager) {
            ((GridLayoutManager) mContent.getLayoutManager()).setSpanCount(getSpanCount());
        }
    }

    // ---------------- Content ----------------

    @Override
    public void updateSection(VideoGroup group) {
        if (group == null) {
            return;
        }

        hideError();
        mRefresh.setRefreshing(false);

        if (mRowsAdapter != null) {
            mRowsAdapter.update(group);
        } else if (mChannelAdapter != null && group.getPosition() == 0) {
            applyToList(mChannelAdapter, group);
        } else if (mGridAdapter != null) {
            applyToList(mGridAdapter, group);
        }
    }

    /**
     * Same rules as the TV VideoGridFragment.
     */
    private void applyToList(VideoListAdapter adapter, VideoGroup group) {
        switch (group.getAction()) {
            case VideoGroup.ACTION_REPLACE:
                adapter.clear();
                break;
            case VideoGroup.ACTION_REMOVE:
                adapter.remove(group);
                return;
            case VideoGroup.ACTION_REMOVE_AUTHOR:
                adapter.removeAuthor(group);
                return;
            case VideoGroup.ACTION_SYNC:
                adapter.sync(group);
                return;
        }

        if (!group.isEmpty()) {
            adapter.add(group);
        }
    }

    @Override
    public void updateSection(SettingsGroup group) {
        hideError();
        mRefresh.setRefreshing(false);

        if (mSettingsAdapter != null) {
            mSettingsAdapter.update(group);
        }
    }

    @Override
    public void clearSection(BrowseSection section) {
        if (mGridAdapter != null) {
            mGridAdapter.clear();
        }
        if (mChannelAdapter != null) {
            mChannelAdapter.clear();
        }
        if (mRowsAdapter != null) {
            mRowsAdapter.clear();
        }
        if (mSettingsAdapter != null) {
            mSettingsAdapter.clear();
        }
    }

    @Override
    public void selectSectionItem(int index) {
        if (index >= 0 && mGridAdapter != null && index < mGridAdapter.getItemCount()) {
            mContent.scrollToPosition(index);
        }
    }

    @Override
    public void selectSectionItem(Video item) {
        if (item != null && mGridAdapter != null) {
            int index = mGridAdapter.indexOfAlt(item);
            if (index != -1) {
                mContent.scrollToPosition(index);
            }
        }
    }

    @Override
    public boolean isEmpty() {
        if (mRowsAdapter != null) {
            return mRowsAdapter.isEmpty();
        }
        if (mGridAdapter != null) {
            return mGridAdapter.isEmpty() && (mChannelAdapter == null || mChannelAdapter.isEmpty());
        }
        if (mSettingsAdapter != null) {
            return mSettingsAdapter.isEmpty();
        }

        return true;
    }

    @Override
    public void focusOnContent() {
        // Touch interface: nothing to focus
    }

    @Override
    public void updateBadge() {
        // No badge in the phone interface
    }

    // ---------------- Progress and errors ----------------

    @Override
    public void showProgressBar(boolean show) {
        mIsProgressShowing = show;

        // May be called from background threads
        mHandler.post(() -> {
            if (show) {
                // The pull-to-refresh spinner already shows the progress
                mProgress.setVisibility(!mRefresh.isRefreshing() && isEmpty() ? View.VISIBLE : View.GONE);
            } else {
                mProgress.setVisibility(View.GONE);
                mRefresh.setRefreshing(false);
            }
        });
    }

    @Override
    public boolean isProgressBarShowing() {
        return mIsProgressShowing;
    }

    @Override
    public void showError(ErrorFragmentData data) {
        if (data == null) {
            return;
        }

        mRefresh.setRefreshing(false);
        mProgress.setVisibility(View.GONE);
        mRefresh.setVisibility(View.INVISIBLE);
        mErrorView.setVisibility(View.VISIBLE);
        mErrorText.setText(data.getMessage());

        String actionText = data.getActionText();
        mErrorAction.setVisibility(actionText != null ? View.VISIBLE : View.GONE);
        mErrorAction.setText(actionText);
        mErrorAction.setOnClickListener(v -> data.onAction());
    }

    private void hideError() {
        mErrorView.setVisibility(View.GONE);
        mRefresh.setVisibility(View.VISIBLE);
    }

    // ---------------- Lifecycle ----------------

    @Override
    protected void onResume() {
        super.onResume();
        mCastUi.onStart();

        if (!mIsFirstResume) {
            mPresenter.onViewResumed();
        }

        mIsFirstResume = false;
    }

    @Override
    protected void onPause() {
        super.onPause();
        mCastUi.onStop();

        mPresenter.onViewPaused();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();

        mHandler.removeCallbacksAndMessages(null);
        mPresenter.onViewDestroyed();
    }
}
