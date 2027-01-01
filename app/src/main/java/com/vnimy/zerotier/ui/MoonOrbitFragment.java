package com.vnimy.zerotier.ui;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.vnimy.zerotier.R;
import com.vnimy.zerotier.ZeroTierApplication;
import com.vnimy.zerotier.events.AddMoonOrbitEvent;
import com.vnimy.zerotier.events.OrbitMoonEvent;
import com.vnimy.zerotier.events.RemoveMoonOrbitEvent;
import com.vnimy.zerotier.model.DaoSession;
import com.vnimy.zerotier.model.MoonOrbit;
import com.vnimy.zerotier.model.MoonOrbitDao;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Moon 入轨配置页面（PS Portal 适配版：移除 AlertDialog / PopupMenu / ACTION_OPEN_DOCUMENT）。
 * Modified for PS Portal edition (2027-01-01).
 */
public class MoonOrbitFragment extends Fragment {

    public static final String TAG = "MoonOrbitFragment";
    private final List<MoonOrbit> moonOrbitList = new ArrayList<>();
    private final EventBus eventBus = EventBus.getDefault();
    private RecyclerViewAdapter recyclerViewAdapter;
    private RecyclerView recyclerView;
    private View emptyView;
    private EditText etMoonWorldId;
    private EditText etMoonSeed;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_moon_orbit_list, container, false);

        this.emptyView = view.findViewById(R.id.no_data);
        this.etMoonWorldId = view.findViewById(R.id.et_moon_world_id);
        this.etMoonSeed = view.findViewById(R.id.et_moon_seed);

        this.recyclerView = view.findViewById(R.id.list_moon_orbit);
        this.recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        this.recyclerViewAdapter = new RecyclerViewAdapter(this.moonOrbitList);
        this.recyclerView.setAdapter(this.recyclerViewAdapter);

        view.findViewById(R.id.btn_add_moon_orbit).setOnClickListener(v -> addOrbitFromInputs());

        updateOrbitList();
        return view;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!this.eventBus.isRegistered(this)) {
            this.eventBus.register(this);
        }
        updateOrbitList();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (this.eventBus.isRegistered(this)) {
            this.eventBus.unregister(this);
        }
    }

    private void addOrbitFromInputs() {
        String worldStr = this.etMoonWorldId.getText().toString().trim().toLowerCase(Locale.US);
        String seedStr = this.etMoonSeed.getText().toString().trim().toLowerCase(Locale.US);
        if (seedStr.isEmpty()) {
            seedStr = worldStr;
        }
        long moonWorldId;
        long moonSeed;
        try {
            moonWorldId = Long.parseLong(worldStr, 16);
            if (moonWorldId < 0 || moonWorldId > 0xffffffffffL) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            Toast.makeText(requireContext(), R.string.moon_world_id_wrong_format, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            moonSeed = Long.parseLong(seedStr, 16);
            if (moonSeed < 0 || moonSeed > 0xffffffffffL) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            Toast.makeText(requireContext(), R.string.moon_seed_wrong_format, Toast.LENGTH_SHORT).show();
            return;
        }
        this.etMoonWorldId.setText("");
        this.etMoonSeed.setText("");
        onAddMoonOrbitEvent(new AddMoonOrbitEvent(moonWorldId, moonSeed, false));
    }

    private void updateOrbitList() {
        DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
        this.moonOrbitList.clear();
        this.moonOrbitList.addAll(daoSession.getMoonOrbitDao().loadAll());
        this.recyclerViewAdapter.notifyDataSetChanged();
        boolean isEmpty = this.moonOrbitList.isEmpty();
        this.emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        this.recyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onAddMoonOrbitEvent(AddMoonOrbitEvent event) {
        long moonWorldId = event.getMoonWorldId();
        long moonSeed = event.getMoonSeed();
        DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
        long existCount = daoSession.getMoonOrbitDao().queryBuilder()
                .where(MoonOrbitDao.Properties.MoonWorldId.eq(moonWorldId))
                .buildCount().count();
        if (existCount > 0) {
            Toast.makeText(requireContext(), R.string.moon_orbit_exist, Toast.LENGTH_SHORT).show();
            return;
        }
        MoonOrbit moonOrbit = new MoonOrbit(moonWorldId, moonSeed, false);
        daoSession.getMoonOrbitDao().insert(moonOrbit);
        Toast.makeText(requireContext(), R.string.moon_orbit_add_success, Toast.LENGTH_SHORT).show();
        List<MoonOrbit> single = new ArrayList<>();
        single.add(moonOrbit);
        this.eventBus.post(new OrbitMoonEvent(single));
        updateOrbitList();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRemoveMoonOrbitEvent(RemoveMoonOrbitEvent event) {
        DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
        MoonOrbit moonOrbit = daoSession.getMoonOrbitDao().queryBuilder()
                .where(MoonOrbitDao.Properties.MoonWorldId.eq(event.getMoonWorldId()),
                        MoonOrbitDao.Properties.MoonSeed.eq(event.getMoonSeed()))
                .build().unique();
        if (moonOrbit != null) {
            moonOrbit.deleteCacheFile(requireContext());
            daoSession.delete(moonOrbit);
            Toast.makeText(requireContext(), R.string.moon_orbit_delete_success, Toast.LENGTH_SHORT).show();
        }
        updateOrbitList();
    }

    public class RecyclerViewAdapter extends RecyclerView.Adapter<RecyclerViewAdapter.ViewHolder> {

        private final List<MoonOrbit> mValues;

        public RecyclerViewAdapter(List<MoonOrbit> items) {
            this.mValues = items;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.list_item_moon_orbit, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull final ViewHolder holder, int position) {
            MoonOrbit item = mValues.get(position);
            item.checkCacheFile(requireContext());
            holder.mMoonWorldId.setText("World ID: " + String.format(Locale.US, "%010x", item.getMoonWorldId()));
            holder.mMoonSeed.setText("Seed: " + String.format(Locale.US, "%010x", item.getMoonSeed()));
            if (item.getFromFile()) {
                holder.mMoonConfig.setText(R.string.external_file);
                holder.btnDeleteCache.setVisibility(View.GONE);
            } else if (item.isCacheFile()) {
                holder.mMoonConfig.setText(R.string.cached);
                holder.btnDeleteCache.setVisibility(View.VISIBLE);
            } else {
                holder.mMoonConfig.setText(R.string.wait_to_fetch);
                holder.btnDeleteCache.setVisibility(View.GONE);
            }
            holder.btnDeleteCache.setOnClickListener(v -> {
                item.deleteCacheFile(requireContext());
                Toast.makeText(requireContext(), R.string.cached_moon_file_delete, Toast.LENGTH_SHORT).show();
                updateOrbitList();
            });
            holder.btnDelete.setOnClickListener(v ->
                    MoonOrbitFragment.this.eventBus.post(new RemoveMoonOrbitEvent(item.getMoonWorldId(), item.getMoonSeed())));
        }

        @Override
        public int getItemCount() {
            return mValues.size();
        }

        public class ViewHolder extends RecyclerView.ViewHolder {
            public final TextView mMoonWorldId;
            public final TextView mMoonSeed;
            public final TextView mMoonConfig;
            public final Button btnDeleteCache;
            public final Button btnDelete;

            public ViewHolder(View view) {
                super(view);
                mMoonWorldId = view.findViewById(R.id.moon_world_id);
                mMoonSeed = view.findViewById(R.id.moon_seed);
                mMoonConfig = view.findViewById(R.id.moon_config);
                btnDeleteCache = view.findViewById(R.id.btn_moon_delete_cache);
                btnDelete = view.findViewById(R.id.btn_moon_delete);
            }
        }
    }
}
