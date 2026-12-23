package com.fongmi.android.tv.player;

import android.content.Context;

import androidx.media3.exoplayer.ExoPlayer;

public class PlayerManager {
    public static PlayerManager instance;
    public ExoPlayer player;

    public static synchronized PlayerManager getInstance() {
        if (instance == null) instance = new PlayerManager();
        return instance;
    }

    public synchronized ExoPlayer getPlayer(Context context) {
        if (player == null && context != null) {
            player = new ExoPlayer.Builder(context.getApplicationContext()).build();
        }
        return player;
    }
}
