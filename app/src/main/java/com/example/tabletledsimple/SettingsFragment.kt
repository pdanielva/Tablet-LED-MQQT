package com.example.tabletledsimple

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat

class SettingsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = Settings.PREFS
        setPreferencesFromResource(R.xml.prefs, rootKey)

        // If discovery toggle changes, flag republish on next connect
        findPreference<SwitchPreferenceCompat>(Settings.KEY_DISCOVERY)
            ?.setOnPreferenceChangeListener { _, _ ->
                Settings.setDirty(requireContext(), true)
                true
            }
    }
}
