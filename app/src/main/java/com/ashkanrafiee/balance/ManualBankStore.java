package com.ashkanrafiee.balance;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * User-created bank balances. Stored separately from SMS-derived snapshots so an inbox scan
 * can never overwrite or discard an account entered by the user.
 */
final class ManualBankStore {
    static final String KEY = "manual_bank_accounts";
    static final String SENDER = "manual";
    private static final int VERSION = 1;

    private ManualBankStore() { }

    static LinkedHashMap<String, Bank> read(Context context) throws Exception {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            String encrypted = DataGeneration.dataPrefs(context).getString(KEY, null);
            LinkedHashMap<String, Bank> out = new LinkedHashMap<>();
            if (encrypted == null) return out;
            JSONObject root = new JSONObject(BalanceData.decryptStorePayload(encrypted));
            if (root.optInt("version", -1) != VERSION)
                throw new IllegalStateException("unsupported manual bank store version");
            JSONArray rows = root.getJSONArray("accounts");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String name = row.getString("name");
                String account = row.isNull("account") ? null : row.getString("account");
                long amount = row.getLong("amount");
                long date = row.getLong("date");
                validate(name, account, date);
                String storageKey = BalanceData.storageKey(name, account);
                if (out.containsKey(storageKey))
                    throw new IllegalStateException("duplicate manual bank account");
                out.put(storageKey, new Bank(name, amount, date, SENDER, account));
            }
            return out;
        }
    }

    static boolean add(Context context, String name, String account, long amount)
            throws Exception {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            validate(name, account, System.currentTimeMillis());
            LinkedHashMap<String, Bank> accounts = read(context);
            String key = BalanceData.storageKey(name, account);
            if (accounts.containsKey(key)
                    || BalanceData.read(context).containsKey(key)) return false;
            accounts.put(key, new Bank(name, amount, System.currentTimeMillis(), SENDER, account));
            write(context, accounts);
            return true;
        }
    }

    /** Imported manual entries use newest-date-wins, without touching the SMS balance store. */
    static void write(Context context, Map<String, Bank> accounts) throws Exception {
        synchronized (BalanceData.class) {
            JSONArray rows = new JSONArray();
            java.util.HashSet<String> keys = new java.util.HashSet<>();
            for (Map.Entry<String, Bank> entry : accounts.entrySet()) {
                Bank bank = entry.getValue();
                if (bank == null || !SENDER.equals(bank.sender))
                    throw new IllegalArgumentException("invalid manual bank source");
                validate(bank.name, bank.account, bank.date);
                String key = BalanceData.storageKey(bank.name, bank.account);
                if (!key.equals(entry.getKey()) || !keys.add(key))
                    throw new IllegalArgumentException("invalid or duplicate manual bank key");
                JSONObject row = new JSONObject().put("name", bank.name)
                    .put("account", bank.account == null ? JSONObject.NULL : bank.account)
                    .put("amount", bank.amount).put("date", bank.date);
                rows.put(row);
            }
            String plain = new JSONObject().put("version", VERSION)
                .put("accounts", rows).toString();
            String encrypted = BalanceData.encryptStorePayload(plain);
            if (!DataGeneration.dataPrefs(context).edit().putString(KEY, encrypted).commit())
                throw new IllegalStateException("manual bank store commit failed");
        }
    }

    static void mergeInto(Context context, Map<String, Bank> smsBalances) throws Exception {
        synchronized (BalanceData.class) {
            LinkedHashMap<String, Bank> manual = read(context);
            boolean changed = false;
            for (String key : new java.util.ArrayList<>(manual.keySet())) {
                Bank sms = smsBalances.get(key);
                Bank entered = manual.get(key);
                if (sms != null && sms.date >= entered.date) {
                    // A same-account SMS snapshot supersedes the manual opening balance only
                    // when the SMS evidence is at least as recent.
                    manual.remove(key);
                    changed = true;
                } else if (sms != null) {
                    // The user's manual count is newer than the last message in the inbox.
                    smsBalances.put(key, entered);
                }
            }
            if (changed) write(context, manual);
            for (Map.Entry<String, Bank> entry : manual.entrySet())
                smsBalances.put(entry.getKey(), entry.getValue());
        }
    }

    static LinkedHashMap<String, Bank> withManualAccounts(Context context,
            LinkedHashMap<String, Bank> smsBalances) throws Exception {
        mergeInto(context, smsBalances);
        return smsBalances;
    }

    static boolean remove(Context context, String key) throws Exception {
        synchronized (BalanceData.class) {
            LinkedHashMap<String, Bank> accounts = read(context);
            if (accounts.remove(key) == null) return false;
            write(context, accounts);
            return true;
        }
    }

    static int mergeImported(Context context, Bank incoming) throws Exception {
        synchronized (BalanceData.class) {
            LinkedHashMap<String, Bank> accounts = read(context);
            String key = BalanceData.storageKey(incoming.name, incoming.account);
            Bank old = accounts.get(key);
            if (old != null && old.date >= incoming.date) return 0;
            accounts.put(key, new Bank(incoming.name, incoming.amount, incoming.date,
                SENDER, incoming.account));
            write(context, accounts);
            return old == null ? 1 : 2;
        }
    }

    private static void validate(String name, String account, long date) {
        if (name == null || name.trim().isEmpty() || name.length() > 80
                || name.indexOf('|') >= 0 || (account != null
                && (account.length() > 64 || account.indexOf('|') >= 0)) || date <= 0)
            throw new IllegalArgumentException("invalid manual bank account");
    }
}
