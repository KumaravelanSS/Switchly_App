package com.Kumaravelan.allinonemessenger;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import android.graphics.Color;
import android.view.WindowManager;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class MainActivity extends AppCompatActivity {

    private final Map<Integer, WebView> webViewMap = new HashMap<>();
    private final Map<Integer, String> urlMap = new HashMap<>();

    // NEW: Track the error state of EACH tab independently
    private final Map<Integer, Boolean> tabErrorMap = new HashMap<>();

    // NEW: Track which WebViews have been initialized
    private final Map<Integer, Boolean> initializedTabs = new HashMap<>();

    private WebView activeWebView;
    private int activeTabId;

    private LinearLayout loadingLayout;
    private TextView loadingText;
    private ValueCallback<Uri[]> filePathCallback;

    private BottomNavigationView bottomNav;
    private LinearLayout errorLayout;
    private FrameLayout fullscreenContainer;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ConnectivityManager.NetworkCallback networkCallback;
    private View refreshButton, hideBarsButton;
    private boolean isImmersive = false;


    private static final int PERMISSION_REQUEST_CODE = 1001;

    private final ActivityResultLauncher<Intent> fileChooserLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (filePathCallback == null) return;
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    String dataString = result.getData().getDataString();
                    if (dataString != null) {
                        filePathCallback.onReceiveValue(new Uri[]{Uri.parse(dataString)});
                    } else {
                        filePathCallback.onReceiveValue(null);
                    }
                } else {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = null;
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Transparent status + nav bars so glass bleeds edge to edge

        setContentView(R.layout.activity_main);
        int nightMode = getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;

        if (nightMode == android.content.res.Configuration.UI_MODE_NIGHT_YES) {
            getWindow().getDecorView().setBackgroundColor(Color.BLACK);
        } else {
            // Light lavender background to match the theme
            getWindow().getDecorView().setBackgroundColor(Color.parseColor("#FBFBFF"));
        }

        // Fix: Force Status Bar to Purple so white icons are visible
        getWindow().setStatusBarColor(ContextCompat.getColor(this, R.color.purple_primary));

        loadingLayout = findViewById(R.id.loadingLayout);
        loadingText = findViewById(R.id.loadingText);
        bottomNav = findViewById(R.id.bottom_navigation);
        bottomNav.setItemIconTintList(null);
        // Force the icons to use their original colors even when selected
        bottomNav.setItemActiveIndicatorEnabled(true);
        errorLayout = findViewById(R.id.errorLayout);
        fullscreenContainer = findViewById(R.id.fullscreen_container);
        Button tryAgainButton = findViewById(R.id.tryAgainButton);

        if (tryAgainButton != null) {
            tryAgainButton.setOnClickListener(v -> retryLoadingPage());
        }

        webViewMap.put(R.id.nav_whatsapp, findViewById(R.id.webView_whatsapp));
        webViewMap.put(R.id.nav_telegram, findViewById(R.id.webView_telegram));
        webViewMap.put(R.id.nav_instagram, findViewById(R.id.webView_instagram));
        webViewMap.put(R.id.nav_gmail, findViewById(R.id.webView_gmail));
        webViewMap.put(R.id.nav_youtube, findViewById(R.id.webView_youtube));

        urlMap.put(R.id.nav_whatsapp, "https://web.whatsapp.com");
        urlMap.put(R.id.nav_telegram, "https://web.telegram.org");
        urlMap.put(R.id.nav_instagram, "https://instagram.com");
        urlMap.put(R.id.nav_gmail, "https://mail.google.com");
        urlMap.put(R.id.nav_youtube, "https://www.youtube.com");

        checkAndRequestPermissions();

        // Initialize only the first tab to save memory and avoid ANR
        switchTab(R.id.nav_whatsapp);

        bottomNav.setOnItemSelectedListener(item -> {
            switchTab(item.getItemId());
            return true;
        });

        // Initialize Control Buttons
        refreshButton = findViewById(R.id.refreshButton);
        hideBarsButton = findViewById(R.id.hideBarsButton);

        if (refreshButton != null) {
            refreshButton.setOnClickListener(v -> {
                if (activeWebView != null) activeWebView.reload();
            });
        }

        if (hideBarsButton != null) {
            hideBarsButton.setOnClickListener(v -> {
                if (isImmersive) {
                    exitImmersiveMode();
                } else {
                    enterImmersiveMode();
                }
            });
        }

        // Add back button handling for WebViews
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (customView != null) {
                    // Manual exit from fullscreen
                    fullscreenContainer.removeView(customView);
                    fullscreenContainer.setVisibility(View.GONE);
                    customView = null;
                    if (customViewCallback != null) customViewCallback.onCustomViewHidden();
                } else if (activeWebView != null && activeWebView.canGoBack()) {
                    activeWebView.goBack();
                } else {
                    setEnabled(false);
                    onBackPressed();
                }
            }
        });

        registerNetworkCallback();
    }

    private void registerNetworkCallback() {
        ConnectivityManager connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager != null) {
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(android.net.Network network) {
                    super.onAvailable(network);
                    runOnUiThread(() -> {
                        // Automatically resume if we were in an error state
                        if (activeWebView != null && Boolean.TRUE.equals(tabErrorMap.get(activeTabId))) {
                            tabErrorMap.put(activeTabId, false);
                            if (errorLayout != null) errorLayout.setVisibility(View.GONE);
                            activeWebView.setVisibility(View.VISIBLE);
                            activeWebView.onResume();
                        }
                    });
                }

                @Override
                public void onLost(android.net.Network network) {
                    super.onLost(network);
                    runOnUiThread(() -> {
                        if (activeWebView != null) {
                            tabErrorMap.put(activeTabId, true);
                            showCustomErrorPage(activeWebView);
                        }
                    });
                }
            };
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (networkCallback != null) {
            ConnectivityManager connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connectivityManager != null) {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            }
        }
    }

    private void checkAndRequestPermissions() {
        List<String> permissionsNeeded = new ArrayList<>();
        permissionsNeeded.add(Manifest.permission.CAMERA);
        permissionsNeeded.add(Manifest.permission.RECORD_AUDIO);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionsNeeded.add(Manifest.permission.READ_MEDIA_IMAGES);
            permissionsNeeded.add(Manifest.permission.READ_MEDIA_VIDEO);
            permissionsNeeded.add(Manifest.permission.READ_MEDIA_AUDIO);
        } else {
            permissionsNeeded.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            permissionsNeeded.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }

        List<String> listPermissionsAssign = new ArrayList<>();
        for (String perm : permissionsNeeded) {
            if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
                listPermissionsAssign.add(perm);
            }
        }

        if (!listPermissionsAssign.isEmpty()) {
            ActivityCompat.requestPermissions(this, listPermissionsAssign.toArray(new String[0]), PERMISSION_REQUEST_CODE);
        }
    }

    private void switchTab(int id) {
        WebView targetWebView = webViewMap.get(id);
        if (targetWebView == null) return;

        activeTabId = id;

        // Initialize on demand
        if (!Boolean.TRUE.equals(initializedTabs.get(id))) {
            tabErrorMap.put(id, false);
            setupWebView(targetWebView, id);
            initializedTabs.put(id, true);
        }

        // Hide and pause all WebViews
        for (WebView wv : webViewMap.values()) {
            if (wv != null) {
                wv.setVisibility(View.GONE);
                wv.onPause(); // Stops video/audio
                wv.pauseTimers(); // Stops JavaScript timers
            }
        }

        activeWebView = targetWebView;
        activeWebView.onResume();
        activeWebView.resumeTimers();

        boolean isBroken = Boolean.TRUE.equals(tabErrorMap.getOrDefault(id, false));

        if (isBroken) {
            showCustomErrorPage(targetWebView);
        } else if (targetWebView.getUrl() == null) {
            String urlToLoad = Objects.requireNonNull(urlMap.get(id));
            startLoadingState(targetWebView, urlToLoad);
        } else {
            // If it's a healthy page, just make it visible
            if (errorLayout != null) errorLayout.setVisibility(View.GONE);

            // FIX: Only dismiss loading if progress is actually 100%
            if (targetWebView.getProgress() < 100) {
                loadingLayout.setVisibility(View.VISIBLE);
                loadingLayout.setAlpha(1.0f);
                loadingText.setText(R.string.connecting);
            } else {
                if (loadingLayout != null) {
                    loadingLayout.clearAnimation();
                    loadingLayout.setVisibility(View.GONE);
                }
            }

            targetWebView.setVisibility(View.VISIBLE);
            targetWebView.onResume();
        }
    }

    private void startLoadingState(WebView webView, String url) {
        if (!isNetworkAvailable()) {
            tabErrorMap.put(activeTabId, true); // Mark as broken
            showCustomErrorPage(webView);
            return;
        }

        // Internet is available! Clear the error state
        tabErrorMap.put(activeTabId, false);
        if (errorLayout != null) errorLayout.setVisibility(View.GONE);

        // Make sure it is visible so WebChromeClient can draw the loading states
        webView.setVisibility(View.VISIBLE);
        webView.onResume(); // WAKE UP the WebView so it actually renders
        loadingLayout.setVisibility(View.VISIBLE);
        loadingLayout.setAlpha(1.0f);
        loadingText.setText(R.string.loading_initializing);

        webView.loadUrl(url); // This will overwrite the default Android error page
    }

    private void showCustomErrorPage(WebView webView) {
        if (webView != null) {
            webView.onPause(); // Pause video/audio immediately
            webView.setVisibility(View.GONE); // Hide the website
        }
        loadingLayout.setVisibility(View.GONE);
        if (errorLayout != null) {
            errorLayout.setVisibility(View.VISIBLE);
        }
    }

    private void retryLoadingPage() {
        if (activeWebView != null) {
            String currentUrl = activeWebView.getUrl();
            String urlToLoad = (currentUrl != null && !currentUrl.equals("about:blank")) 
                ? currentUrl 
                : Objects.requireNonNull(urlMap.get(activeTabId));
            startLoadingState(activeWebView, urlToLoad);
        }
    }

    private boolean isNetworkAvailable() {
        ConnectivityManager connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager != null) {
            android.net.NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.getActiveNetwork());
            return capabilities != null && (
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            );
        }
        return false;
    }

    private void enterImmersiveMode() {
        isImmersive = true;
        // Hide UI elements
        if (bottomNav != null) bottomNav.setVisibility(View.GONE);
        if (refreshButton != null) refreshButton.setVisibility(View.GONE);
        
        // Keep only the Hide/Show button visible as a toggle
        if (hideBarsButton != null) {
            hideBarsButton.setVisibility(View.VISIBLE);
            com.google.android.material.floatingactionbutton.FloatingActionButton fab = (com.google.android.material.floatingactionbutton.FloatingActionButton) hideBarsButton;
            fab.setImageResource(android.R.drawable.ic_menu_revert); // Change icon to "Restore"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN);
        }
    }

    private void exitImmersiveMode() {
        isImmersive = false;
        // Show UI elements
        if (bottomNav != null) bottomNav.setVisibility(View.VISIBLE);
        if (refreshButton != null) refreshButton.setVisibility(View.VISIBLE);
        if (hideBarsButton != null) {
            hideBarsButton.setVisibility(View.VISIBLE);
            com.google.android.material.floatingactionbutton.FloatingActionButton fab = (com.google.android.material.floatingactionbutton.FloatingActionButton) hideBarsButton;
            fab.setImageResource(android.R.drawable.ic_menu_close_clear_cancel); // Change icon back to "Hide"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    // UPDATED: Now accepts the Tab ID so it knows exactly which tab is throwing an error
    private void setupWebView(WebView webView, int tabId) {
        if (webView == null) return;
        webView.setBackgroundColor(android.graphics.Color.WHITE);
        WebSettings webSettings = webView.getSettings();
        webSettings.setJavaScriptEnabled(true);
        webSettings.setDomStorageEnabled(true);
        webSettings.setDatabaseEnabled(true);
        webSettings.setLoadWithOverviewMode(true);
        webSettings.setUseWideViewPort(true);
        webSettings.setBuiltInZoomControls(true);
        webSettings.setDisplayZoomControls(false);
        webSettings.setAllowFileAccess(true);
        webSettings.setAllowContentAccess(true);
        webSettings.setMediaPlaybackRequiresUserGesture(false);
        webSettings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        // Prevent automatic focus on load
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        webView.clearFocus();

        // HIDE ON SCROLL: Only for Instagram to maximize Reel viewing area
        // HIDE ON SCROLL: Only for Instagram to maximize Reel viewing area
        if (tabId == R.id.nav_instagram) {
            webView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                // Only hide when scrolling down. 
                // Once hidden, it stays hidden until the manual button is clicked.
                if (scrollY > oldScrollY && Math.abs(scrollY - oldScrollY) > 20 && scrollY > 50) {
                    if (!isImmersive) enterImmersiveMode();
                }
            });
        }

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        // FIX: Use Desktop agent ONLY for WhatsApp/Telegram (they require it)
        // Use Mobile agent for Instagram/YouTube so Reels/Videos fill the screen
        if (tabId == R.id.nav_whatsapp || tabId == R.id.nav_telegram) {
            String desktopAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
            webSettings.setUserAgentString(desktopAgent);
        } else {
            webSettings.setUserAgentString(null); // Use default Mobile Agent
        }

        webView.setWebViewClient(new WebViewClient() {

            // 1. ADD THIS: Legacy URL override for older Android versions / bad redirects
            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return false;
            }

            // 2. Modern URL override
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            // 3. ADD THIS: Prevents emulators from white-screening due to silent SSL rejections
            @Override
            public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                handler.proceed(); // Ignore SSL errors so the page actually renders
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (!"about:blank".equals(url)) {
                    tabErrorMap.put(tabId, false);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if ("about:blank".equals(url)) return; // Ignore the error cleanup page

                if (view == activeWebView) {
                    // Check if this tab has an error BEFORE showing it
                    boolean isBroken = Boolean.TRUE.equals(tabErrorMap.getOrDefault(tabId, false));
                    
                    if (isBroken) {
                        showCustomErrorPage(view);
                    } else {
                        loadingLayout.setVisibility(View.GONE);
                        view.setVisibility(View.VISIBLE);
                        view.bringToFront();
                    }
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) {
                    tabErrorMap.put(tabId, true); // Mark as broken
                    if (activeTabId == tabId) {
                        showCustomErrorPage(view);
                    }
                }
            }

            // Legacy error handling for older APIs or specific edge cases
            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                super.onReceivedError(view, errorCode, description, failingUrl);
                tabErrorMap.put(tabId, true); // Mark as broken
                if (activeTabId == tabId) {
                    showCustomErrorPage(view);
                }
            }


        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    onHideCustomView();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                
                if (bottomNav != null) bottomNav.setVisibility(View.GONE);
                enterImmersiveMode();
                
                fullscreenContainer.addView(customView);
                fullscreenContainer.setVisibility(View.VISIBLE);
                fullscreenContainer.bringToFront();
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                
                if (bottomNav != null) bottomNav.setVisibility(View.VISIBLE);
                exitImmersiveMode();

                fullscreenContainer.removeView(customView);
                fullscreenContainer.setVisibility(View.GONE);
                customView = null;
                customViewCallback.onCustomViewHidden();
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                // FIX: Only update the loading UI if the progress is coming from the currently active tab
                if (view == activeWebView) {
                    // Check if THIS specific tab is broken
                    if (Boolean.TRUE.equals(tabErrorMap.getOrDefault(tabId, false))) return;

                    if (newProgress < 100) {
                        if (loadingLayout.getVisibility() == View.GONE) {
                            loadingLayout.setVisibility(View.VISIBLE);
                            loadingLayout.setAlpha(1.0f);
                        }

                        if (newProgress < 20) {
                            loadingText.setText(R.string.loading_initializing);
                        } else if (newProgress < 60) {
                            loadingText.setText(R.string.connecting);
                        } else {
                            loadingText.setText(R.string.loading_almost_done);
                        }
                    } else {
                        // Check if this tab is broken before hiding the loading screen
                        if (Boolean.TRUE.equals(tabErrorMap.getOrDefault(tabId, false))) {
                            showCustomErrorPage(view);
                        } else {
                            loadingLayout.setVisibility(View.GONE);
                            view.setVisibility(View.VISIBLE);
                            view.bringToFront();
                        }
                    }
                }
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                List<String> grantedResources = new ArrayList<>();
                for (String resource : request.getResources()) {
                    if (resource.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                        if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            grantedResources.add(resource);
                        }
                    } else if (resource.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                        if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            grantedResources.add(resource);
                        }
                    } else {
                        grantedResources.add(resource);
                    }
                }

                if (!grantedResources.isEmpty()) {
                    request.grant(grantedResources.toArray(new String[0]));
                } else {
                    request.deny();
                }
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;

                Intent intent = fileChooserParams.createIntent();
                try {
                    fileChooserLauncher.launch(intent);
                } catch (Exception e) {
                    MainActivity.this.filePathCallback = null;
                    return false;
                }
                return true;
            }
        });
    }


}