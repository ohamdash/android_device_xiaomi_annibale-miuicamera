package com.xiaomi.camera.qr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.net.wifi.WifiNetworkSuggestion;
import android.os.PersistableBundle;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Event;
import android.provider.ContactsContract.CommonDataKinds.Nickname;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal;
import android.provider.ContactsContract.CommonDataKinds.Website;
import android.provider.ContactsContract.Intents.Insert;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.Result;
import com.google.zxing.client.result.AddressBookParsedResult;
import com.google.zxing.client.result.CalendarParsedResult;
import com.google.zxing.client.result.EmailAddressParsedResult;
import com.google.zxing.client.result.GeoParsedResult;
import com.google.zxing.client.result.ParsedResult;
import com.google.zxing.client.result.ResultParser;
import com.google.zxing.client.result.SMSParsedResult;
import com.google.zxing.client.result.TelParsedResult;
import com.google.zxing.client.result.URIParsedResult;
import com.google.zxing.client.result.WifiParsedResult;
import com.google.zxing.client.result.WifiResultParser;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Locale;

/** Actions for payloads already decoded by Camera. This code uses the bundled ZXing parser. */
public final class QrResultDialog {
    // Camera forwards other activity results to its existing handlers. This code only needs
    // a unique request code so that Android Settings can return its save/cancel result.
    private static final int WIFI_REQUEST = 0x7166;
    private static final String SETTINGS_PACKAGE = "com.android.settings";

    private QrResultDialog() {}

    public static void show(Activity activity, String raw) {
        if (TextUtils.isEmpty(raw) || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        String payload = raw.startsWith("\ufeff") ? raw.substring(1) : raw;
        // Handle even malformed Wi-Fi payloads here so their password never becomes preview text.
        if (payload.regionMatches(true, 0, "WIFI:", 0, 5)) {
            showWifi(activity, payload);
            return;
        }

        ParsedResult result = ResultParser.parseResult(qr(payload));
        AlertDialog.Builder dialog = baseDialog(activity, "QR code")
                .setMessage(result.getDisplayResult())
                .setNeutralButton(android.R.string.copy, (button, which) -> copy(activity, raw));
        if (result instanceof AddressBookParsedResult) {
            dialog.setTitle("Contact");
            action(dialog, activity, "Add contact", contactIntent((AddressBookParsedResult) result));
        } else if (result instanceof EmailAddressParsedResult) {
            dialog.setTitle("Email");
            action(dialog, activity, "Compose email", emailIntent((EmailAddressParsedResult) result));
        } else if (result instanceof SMSParsedResult) {
            dialog.setTitle("Text message");
            action(dialog, activity, "Compose message", smsIntent((SMSParsedResult) result));
        } else if (result instanceof TelParsedResult) {
            dialog.setTitle("Phone number");
            String number = ((TelParsedResult) result).getNumber();
            action(dialog, activity, "Dial", new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)));
        } else if (result instanceof GeoParsedResult) {
            dialog.setTitle("Location");
            Uri location = Uri.parse(((GeoParsedResult) result).getGeoURI());
            action(dialog, activity, "Open map", new Intent(Intent.ACTION_VIEW, location));
        } else if (result instanceof CalendarParsedResult) {
            dialog.setTitle("Calendar event");
            action(dialog, activity, "Add event", calendarIntent((CalendarParsedResult) result));
        } else if (result instanceof URIParsedResult) {
            // ZXing recognizes bare host names as URLs, so use its normalized URI.
            Uri link = webLink(((URIParsedResult) result).getURI());
            if (link != null) {
                dialog.setMessage(link.toString());
                action(dialog, activity, "Open link", new Intent(Intent.ACTION_VIEW, link)
                        .addCategory(Intent.CATEGORY_BROWSABLE));
            } else {
                dialog.setMessage(raw);
            }
        }
        dialog.show();
    }

    private static Result qr(String payload) {
        return new Result(payload, null, null, BarcodeFormat.QR_CODE);
    }

    private static AlertDialog.Builder baseDialog(Activity activity, String title) {
        return new AlertDialog.Builder(activity).setTitle(title)
                .setNegativeButton(android.R.string.cancel, null);
    }

    private static void showWifi(Activity activity, String payload) {
        WifiParsedResult network = new WifiResultParser().parse(qr("WIFI:" + payload.substring(5)));
        AlertDialog.Builder dialog = baseDialog(activity, "Wi-Fi network");
        if (network == null || TextUtils.isEmpty(network.getSsid())) {
            dialog.setMessage("This code does not contain a valid network name.").show();
            return;
        }

        dialog.setMessage(network.getSsid());
        WifiNetworkSuggestion suggestion = wifiSuggestion(network);
        if (suggestion == null) {
            dialog.setMessage(network.getSsid() + "\n\nUnsupported or invalid Wi-Fi settings.");
            action(dialog, activity, "Open Wi-Fi settings",
                    new Intent(Settings.ACTION_WIFI_SETTINGS).setPackage(SETTINGS_PACKAGE));
        } else {
            ArrayList<WifiNetworkSuggestion> networks = new ArrayList<>(1);
            networks.add(suggestion);
            Intent intent = new Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
                    .setPackage(SETTINGS_PACKAGE)
                    .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, networks);
            dialog.setPositiveButton("Join Wi-Fi", (button, which) -> launch(activity, intent, true));
        }
        dialog.show();
    }

    private static WifiNetworkSuggestion wifiSuggestion(WifiParsedResult network) {
        String password = network.getPassword();
        String encryption = network.getNetworkEncryption();
        if (encryption == null) {
            return null;
        }
        String security = encryption.trim().toUpperCase(Locale.ROOT);
        try {
            WifiNetworkSuggestion.Builder builder = new WifiNetworkSuggestion.Builder()
                    .setSsid(network.getSsid()).setIsHiddenSsid(network.isHidden());
            switch (security) {
                case "NOPASS":
                    if (!TextUtils.isEmpty(password)) {
                        return null;
                    }
                    break;
                case "OWE":
                    if (!TextUtils.isEmpty(password)) {
                        return null;
                    }
                    builder.setIsEnhancedOpen(true);
                    break;
                case "WPA":
                case "WPA2":
                case "WPA2-PSK":
                    if (password == null || password.length() < 8 || password.length() > 63) {
                        return null;
                    }
                    builder.setWpa2Passphrase(password);
                    break;
                case "SAE":
                case "WPA3":
                case "WPA3-SAE":
                    if (TextUtils.isEmpty(password) || password.length() > 63) {
                        return null;
                    }
                    builder.setWpa3Passphrase(password);
                    break;
                default:
                    return null;
            }
            return builder.build();
        } catch (IllegalArgumentException | IllegalStateException invalidNetwork) {
            return null;
        }
    }

    private static Intent contactIntent(AddressBookParsedResult contact) {
        Intent intent = new Intent(Insert.ACTION, ContactsContract.Contacts.CONTENT_URI)
                .putExtra(Insert.FULL_MODE, true)
                .putExtra(Insert.NAME, first(contact.getNames()))
                .putExtra(Insert.PHONETIC_NAME, contact.getPronunciation())
                .putExtra(Insert.COMPANY, contact.getOrg())
                .putExtra(Insert.JOB_TITLE, contact.getTitle())
                .putExtra(Insert.NOTES, contact.getNote());
        ArrayList<ContentValues> rows = new ArrayList<>();
        addRows(rows, Phone.CONTENT_ITEM_TYPE, Phone.NUMBER,
                contact.getPhoneNumbers(), contact.getPhoneTypes());
        addRows(rows, Email.CONTENT_ITEM_TYPE, Email.ADDRESS,
                contact.getEmails(), contact.getEmailTypes());
        addRows(rows, StructuredPostal.CONTENT_ITEM_TYPE, StructuredPostal.FORMATTED_ADDRESS,
                contact.getAddresses(), contact.getAddressTypes());
        addRows(rows, Website.CONTENT_ITEM_TYPE, Website.URL, contact.getURLs(), null);
        addRows(rows, Nickname.CONTENT_ITEM_TYPE, Nickname.NAME, contact.getNicknames(), null);
        String birthday = birthday(contact.getBirthday());
        if (birthday != null) {
            ContentValues row = new ContentValues();
            row.put(ContactsContract.Data.MIMETYPE, Event.CONTENT_ITEM_TYPE);
            row.put(Event.START_DATE, birthday);
            row.put(Event.TYPE, Event.TYPE_BIRTHDAY);
            rows.add(row);
        }
        return intent.putParcelableArrayListExtra(Insert.DATA, rows);
    }

    private static void addRows(ArrayList<ContentValues> rows, String mime, String column,
            String[] values, String[] types) {
        if (values == null) {
            return;
        }
        for (int i = 0; i < values.length; i++) {
            if (TextUtils.isEmpty(values[i])) {
                continue;
            }
            ContentValues row = new ContentValues();
            row.put(ContactsContract.Data.MIMETYPE, mime);
            row.put(column, values[i]);
            if (types != null && i < types.length && !TextUtils.isEmpty(types[i])) {
                // Use a custom label. vCards can combine labels such as HOME and VOICE.
                row.put(ContactsContract.Data.DATA2, 0);
                row.put(ContactsContract.Data.DATA3, types[i]);
            }
            rows.add(row);
        }
    }

    private static String first(String[] values) {
        return values == null || values.length == 0 ? null : values[0];
    }

    private static String birthday(String value) {
        if (TextUtils.isEmpty(value)) {
            return null;
        }
        try {
            DateTimeFormatter format = value.length() == 8 ? DateTimeFormatter.BASIC_ISO_DATE
                    : DateTimeFormatter.ISO_LOCAL_DATE;
            return LocalDate.parse(value, format).toString();
        } catch (DateTimeParseException invalidDate) {
            return null;
        }
    }

    private static Intent emailIntent(EmailAddressParsedResult email) {
        String[] recipients = email.getTos();
        Uri uri = Uri.parse(recipients == null || recipients.length == 0
                ? "mailto:" : "mailto:" + Uri.encode(String.join(",", recipients), "@,"));
        return new Intent(Intent.ACTION_SENDTO, uri)
                .putExtra(Intent.EXTRA_EMAIL, recipients)
                .putExtra(Intent.EXTRA_CC, email.getCCs())
                .putExtra(Intent.EXTRA_BCC, email.getBCCs())
                .putExtra(Intent.EXTRA_SUBJECT, email.getSubject())
                .putExtra(Intent.EXTRA_TEXT, email.getBody());
    }

    private static Intent smsIntent(SMSParsedResult sms) {
        return new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto",
                String.join(";", sms.getNumbers()), null))
                .putExtra("sms_body", sms.getBody());
    }

    private static Intent calendarIntent(CalendarParsedResult event) {
        Intent intent = new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, event.getSummary())
                .putExtra(CalendarContract.Events.EVENT_LOCATION, event.getLocation())
                .putExtra(CalendarContract.Events.DESCRIPTION, event.getDescription())
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.isStartAllDay())
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.getStartTimestamp());
        if (event.getEndTimestamp() >= event.getStartTimestamp()) {
            intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.getEndTimestamp());
        }
        if (event.getAttendees() != null) {
            intent.putExtra(Intent.EXTRA_EMAIL, String.join(",", event.getAttendees()));
        }
        return intent;
    }

    private static Uri webLink(String value) {
        Uri url = Uri.parse(value.trim()).normalizeScheme();
        String scheme = url.getScheme();
        if (("https".equals(scheme) || "http".equals(scheme))
                && !TextUtils.isEmpty(url.getHost()) && url.getUserInfo() == null) {
            return url;
        }
        return null;
    }

    private static void action(AlertDialog.Builder dialog, Activity activity, String label,
            Intent intent) {
        dialog.setPositiveButton(label, (button, which) -> launch(activity, intent, false));
    }

    private static void launch(Activity activity, Intent intent, boolean forWifiResult) {
        try {
            if (forWifiResult) {
                activity.startActivityForResult(intent, WIFI_REQUEST);
            } else {
                activity.startActivity(intent);
            }
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(activity, "No app could handle this QR action", Toast.LENGTH_SHORT).show();
        }
    }

    private static void copy(Activity activity, String raw) {
        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        if (clipboard != null) {
            ClipData clip = ClipData.newPlainText("QR code", raw);
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
            clipboard.setPrimaryClip(clip);
        }
    }
}
