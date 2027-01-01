package com.vnimy.zerotier.ui;

import android.app.Activity;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.vnimy.zerotier.R;
import com.vnimy.zerotier.events.PeerInfoReplyEvent;
import com.vnimy.zerotier.events.PeerInfoRequestEvent;
import com.vnimy.zerotier.util.StringUtils;
import com.zerotier.sdk.Peer;
import com.zerotier.sdk.PeerPhysicalPath;
import com.zerotier.sdk.PeerRole;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Peer 列表展示 Fragment（PS Portal 适配版：支持手柄刷新按钮与完整 10 位地址显示）。
 * Modified for PS Portal edition (2027-01-01).
 */
public class PeerListFragment extends Fragment {

    public static final String TAG = "PeerListFragment";

    private final List<Peer> peerList = new ArrayList<>();
    private final EventBus eventBus = EventBus.getDefault();

    private RecyclerViewAdapter recyclerViewAdapter;
    private RecyclerView recyclerView;
    private SwipeRefreshLayout swipeRefreshLayout;
    private View emptyView;
    private TextView tvPeerCount;

    public static int peerRoleToString(PeerRole peerRole) {
        if (peerRole == null) {
            return R.string.peer_role_leaf;
        }
        switch (peerRole) {
            case PEER_ROLE_PLANET:
                return R.string.peer_role_planet;
            case PEER_ROLE_MOON:
                return R.string.peer_role_moon;
            case PEER_ROLE_LEAF:
            default:
                return R.string.peer_role_leaf;
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_peer_list, container, false);

        this.emptyView = view.findViewById(R.id.no_data);
        this.tvPeerCount = view.findViewById(R.id.tv_peer_count);
        this.recyclerView = view.findViewById(R.id.list_peer);
        this.recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        this.recyclerViewAdapter = new RecyclerViewAdapter(this.peerList);
        this.recyclerView.setAdapter(this.recyclerViewAdapter);

        this.swipeRefreshLayout = view.findViewById(R.id.swipe_refresh_peer);
        this.swipeRefreshLayout.setOnRefreshListener(this::onRefresh);
        view.findViewById(R.id.btn_peer_refresh).setOnClickListener(v -> onRefresh());

        updateEmptyState();
        return view;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!this.eventBus.isRegistered(this)) {
            this.eventBus.register(this);
        }
        onRefresh();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (this.eventBus.isRegistered(this)) {
            this.eventBus.unregister(this);
        }
    }

    public void onRefresh() {
        this.eventBus.post(new PeerInfoRequestEvent());
        new Thread(() -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException ignored) {
            }
            Activity activity = getActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    if (this.swipeRefreshLayout != null) {
                        this.swipeRefreshLayout.setRefreshing(false);
                    }
                });
            }
        }).start();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPeerInfoReplyEvent(PeerInfoReplyEvent event) {
        if (this.swipeRefreshLayout != null) {
            this.swipeRefreshLayout.setRefreshing(false);
        }
        Peer[] peers = event.getPeers();
        if (peers == null) {
            Toast.makeText(requireContext(), R.string.fail_retrieve_peer_list, Toast.LENGTH_SHORT).show();
            updateEmptyState();
            return;
        }
        this.peerList.clear();
        Collections.addAll(this.peerList, peers);
        this.recyclerViewAdapter.notifyDataSetChanged();
        updateEmptyState();
    }

    private void updateEmptyState() {
        boolean isEmpty = this.peerList.isEmpty();
        if (this.emptyView != null) {
            this.emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        }
        if (this.recyclerView != null) {
            this.recyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        }
        if (this.tvPeerCount != null) {
            this.tvPeerCount.setText("当前连接节点（" + this.peerList.size() + " Peers）");
        }
    }

    public class RecyclerViewAdapter extends RecyclerView.Adapter<RecyclerViewAdapter.ViewHolder> {

        private final List<Peer> mValues;

        public RecyclerViewAdapter(List<Peer> items) {
            this.mValues = items;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.list_item_peer, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull final ViewHolder holder, int position) {
            Peer peer = mValues.get(position);
            holder.mAddress.setText(String.format(Locale.US, "%010x", peer.getAddress() & 0xffffffffffL));
            holder.mRole.setText(peerRoleToString(peer.getRole()));
            String clientVersion = getString(R.string.unknown_version);
            if (peer.getVersionMajor() > 0) {
                clientVersion = StringUtils.peerVersionString(peer);
            }
            holder.mVersion.setText(clientVersion);
            holder.mLatency.setText(peer.getLatency() >= 0
                    ? String.format(Locale.US, "%d ms", peer.getLatency()) : "--");
            PeerPhysicalPath preferred = null;
            if (peer.getPaths() != null) {
                for (PeerPhysicalPath path : peer.getPaths()) {
                    if (path.isPreferred()) {
                        preferred = path;
                        break;
                    }
                }
            }
            String strPreferred = getString(R.string.peer_relay);
            if (preferred != null) {
                strPreferred = "DIRECT " + StringUtils.toString(preferred.getAddress());
            }
            holder.mPath.setText(strPreferred);
        }

        @Override
        public int getItemCount() {
            return mValues.size();
        }

        public class ViewHolder extends RecyclerView.ViewHolder {
            public final TextView mAddress;
            public final TextView mRole;
            public final TextView mVersion;
            public final TextView mLatency;
            public final TextView mPath;

            public ViewHolder(View view) {
                super(view);
                mAddress = view.findViewById(R.id.list_peer_addr);
                mRole = view.findViewById(R.id.list_peer_role);
                mVersion = view.findViewById(R.id.list_peer_ver);
                mLatency = view.findViewById(R.id.list_peer_lat);
                mPath = view.findViewById(R.id.list_peer_path);
            }
        }
    }
}
