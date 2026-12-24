#import <AppKit/AppKit.h>
#import <Security/Security.h>
#include <jni.h>

static void throwIllegalState(JNIEnv *env, NSString *message) {
    jclass exceptionClass = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (exceptionClass != NULL) (*env)->ThrowNew(env, exceptionClass, message.UTF8String);
}

static jlong windowPointer(JNIEnv *env, jobject window) {
    jclass componentClass = (*env)->FindClass(env, "java/awt/Component");
    jfieldID peerField = (*env)->GetFieldID(env, componentClass, "peer", "Ljava/awt/peer/ComponentPeer;");
    if (peerField == NULL) return 0;
    jobject peer = (*env)->GetObjectField(env, window, peerField);
    if (peer == NULL) return 0;

    jclass peerClass = (*env)->GetObjectClass(env, peer);
    jfieldID platformWindowField = (*env)->GetFieldID(env, peerClass, "platformWindow", "Lsun/lwawt/PlatformWindow;");
    if (platformWindowField == NULL) return 0;
    jobject platformWindow = (*env)->GetObjectField(env, peer, platformWindowField);
    if (platformWindow == NULL) return 0;

    jclass resourceClass = (*env)->FindClass(env, "sun/lwawt/macosx/CFRetainedResource");
    jfieldID pointerField = (*env)->GetFieldID(env, resourceClass, "ptr", "J");
    return pointerField == NULL ? 0 : (*env)->GetLongField(env, platformWindow, pointerField);
}

static NSMapTable<NSMenuItem *, NSDictionary *> *suppressedMenuShortcuts;

static void suppressMenuShortcuts(NSMenu *menu, NSSet<NSString *> *actions) {
    for (NSMenuItem *item in menu.itemArray) {
        NSString *action = item.action == NULL ? nil : NSStringFromSelector(item.action);
        if ([actions containsObject:action] && item.keyEquivalent.length > 0) {
            [suppressedMenuShortcuts setObject:@{
                @"key": item.keyEquivalent,
                @"modifiers": @(item.keyEquivalentModifierMask)
            } forKey:item];
            item.keyEquivalent = @"";
        }
        if (item.submenu != nil) suppressMenuShortcuts(item.submenu, actions);
    }
}

JNIEXPORT void JNICALL Java_dev_kaiterm_desktop_MacWindowControls_suppressDefaultShortcutsNative(
    JNIEnv *env, jobject self, jobjectArray javaActions
) {
    NSMutableSet<NSString *> *actions = [NSMutableSet set];
    for (jsize i = 0; i < (*env)->GetArrayLength(env, javaActions); i++) {
        jstring value = (*env)->GetObjectArrayElement(env, javaActions, i);
        const char *characters = (*env)->GetStringUTFChars(env, value, NULL);
        [actions addObject:[NSString stringWithUTF8String:characters]];
        (*env)->ReleaseStringUTFChars(env, value, characters);
        (*env)->DeleteLocalRef(env, value);
    }
    dispatch_async(dispatch_get_main_queue(), ^{
        if (suppressedMenuShortcuts == nil) suppressedMenuShortcuts = [NSMapTable weakToStrongObjectsMapTable];
        for (NSMenuItem *item in suppressedMenuShortcuts.keyEnumerator) {
            NSDictionary *shortcut = [suppressedMenuShortcuts objectForKey:item];
            item.keyEquivalent = shortcut[@"key"];
            item.keyEquivalentModifierMask = [shortcut[@"modifiers"] unsignedIntegerValue];
        }
        [suppressedMenuShortcuts removeAllObjects];
        suppressMenuShortcuts([NSApplication sharedApplication].mainMenu, actions);
    });
}

// Sets the app-wide appearance, which native panels (NSOpenPanel/NSSavePanel behind java.awt.FileDialog, alerts)
// follow. `apple.awt.application.appearance` is only read once at AWT startup, so later light/dark changes need this.
JNIEXPORT void JNICALL Java_dev_kaiterm_desktop_MacWindowControls_setAppAppearanceNative(
    JNIEnv *env, jobject self, jboolean dark
) {
    dispatch_async(dispatch_get_main_queue(), ^{
        [NSApplication sharedApplication].appearance =
            [NSAppearance appearanceNamed:dark ? NSAppearanceNameDarkAqua : NSAppearanceNameAqua];
    });
}

// Hand the current mouse-down to AppKit so the window and embedded Swing content move together.
JNIEXPORT void JNICALL Java_dev_kaiterm_desktop_MacWindowControls_performWindowDragNative(
    JNIEnv *env, jobject self, jobject javaWindow
) {
    jlong pointer = windowPointer(env, javaWindow);
    if (pointer == 0 || (*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return;
    }
    NSWindow *window = (__bridge NSWindow *)(void *)pointer;
    NSEvent *event = [NSApp currentEvent];
    if (event != nil && event.type == NSEventTypeLeftMouseDown) {
        [window performWindowDragWithEvent:event];
    }
}

// With a movable window macOS drags it from anywhere in the title bar, which would swallow drags that start on a tab.
JNIEXPORT void JNICALL Java_dev_kaiterm_desktop_MacWindowControls_setWindowMovableNative(
    JNIEnv *env, jobject self, jobject javaWindow, jboolean movable
) {
    jlong pointer = windowPointer(env, javaWindow);
    if (pointer == 0 || (*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return;
    }
    NSWindow *window = (__bridge NSWindow *)(void *)pointer;
    dispatch_async(dispatch_get_main_queue(), ^{
        window.movable = movable ? YES : NO;
        window.movableByWindowBackground = movable ? YES : NO;
    });
}

JNIEXPORT jbyteArray JNICALL Java_dev_kaiterm_desktop_MacWindowControls_loadOrCreateSecretKeyNative(
    JNIEnv *env, jobject self
) {
    NSDictionary *query = @{
        (__bridge id)kSecClass: (__bridge id)kSecClassGenericPassword,
        (__bridge id)kSecAttrService: @"dev.kaiterm.jvm",
        (__bridge id)kSecAttrAccount: @"local-settings",
        (__bridge id)kSecReturnData: @YES,
        (__bridge id)kSecMatchLimit: (__bridge id)kSecMatchLimitOne
    };
    CFTypeRef result = NULL;
    OSStatus status = SecItemCopyMatching((__bridge CFDictionaryRef)query, &result);
    NSData *key = status == errSecSuccess ? CFBridgingRelease(result) : nil;

    if (status == errSecItemNotFound) {
        NSMutableData *generated = [NSMutableData dataWithLength:32];
        if (SecRandomCopyBytes(kSecRandomDefault, generated.length, generated.mutableBytes) != errSecSuccess) {
            throwIllegalState(env, @"Could not generate the macOS Keychain encryption key.");
            return NULL;
        }
        NSMutableDictionary *item = [query mutableCopy];
        [item removeObjectForKey:(__bridge id)kSecReturnData];
        [item removeObjectForKey:(__bridge id)kSecMatchLimit];
        item[(__bridge id)kSecAttrLabel] = @"KaiTerm local settings";
        item[(__bridge id)kSecValueData] = generated;
        status = SecItemAdd((__bridge CFDictionaryRef)item, NULL);
        key = generated;
    }

    if (status != errSecSuccess || key.length != 32) {
        NSString *detail = CFBridgingRelease(SecCopyErrorMessageString(status, NULL)) ?: @"Unknown Keychain error";
        throwIllegalState(env, [NSString stringWithFormat:@"Could not access the macOS Keychain: %@", detail]);
        return NULL;
    }

    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)key.length);
    if (bytes != NULL) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)key.length, (const jbyte *)key.bytes);
    return bytes;
}
