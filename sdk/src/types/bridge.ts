/**
 * The native side of the bridge, as Java exposes it on `window._atak`.
 *
 * Methods documented as "queued" post their work to ATAK's UI thread and return
 * before it runs. Their return value says the call was accepted, not that it was
 * applied. Reads do not queue, so a read straight after a queued write can return
 * the old value. #13 tracks changing this.
 */
export interface NativeBridge {
  getBridgeVersion(): string;
  /** ATAK version the bridge was compiled against. Absent on bridges at or below 0.2.0. */
  getBridgeAtakVersion?(): string;
  getSelfLocation(): string;
  getMapCenter(): string;
  /** Queued. Returns the UID at once; the marker is not on the map yet. */
  addMarker(optionsJson: string): string;
  /** Queued. "true" means the marker was found. */
  updateMarker(uid: string, optionsJson: string): string;
  /** Queued. "true" means the item was found. */
  removeMarker(uid: string): string;
  /** Queued, then animated: getMapCenter() can return the old center. */
  panTo(lat: number, lng: number, zoom: number): void;
  getPreference(key: string): string;
  subscribe(eventName: string): void;
  unsubscribe(eventName: string): void;
  getMapItemsSnapshot(): string;
  getMapItem(uid: string): string;
  getMapGroups(): string;
  getPluginMarkers(): string;
  startMapItemStream(): void;
  stopMapItemStream(): void;
  startCotStream(): void;
  stopCotStream(): void;
  sendCot(cotJson: string, dispatch: string): string;
  sendCotToContacts(cotJson: string, contactUidsJson: string): string;
  registerAction(action: string): void;
  unregisterAction(action: string): void;
  sendBroadcast(action: string, extrasJson: string): void;
  toMGRS(lat: number, lng: number): string;
  toUTM(lat: number, lng: number): string;
  fromMGRS(mgrs: string): string;
  fromUTM(utm: string): string;
  getCoordinateFormat(): string;
  formatCoordinate(lat: number, lng: number): string;
  distanceTo(lat1: number, lng1: number, lat2: number, lng2: number): string;
  /** Queued. "true" means the item was found; getItemMeta() can still return the old value. */
  setItemMeta(uid: string, key: string, value: string): string;
  /** Queued. "true" means the item was found. getItemMeta() on the value throws in Java (#130). */
  setItemMetaDouble(uid: string, key: string, value: number): string;
  /** Queued. "true" means the item was found. getItemMeta() on the value throws in Java (#130). */
  setItemMetaBool(uid: string, key: string, value: boolean): string;
  /** Does not wait for queued writes. Throws in Java for a value stored as a double or boolean (#130). */
  getItemMeta(uid: string, key: string): string;
  /** Not queued: getPreference() sees the new value at once. */
  setPreference(key: string, value: string): string;
  /** Not queued: getPreference() sees the removal at once. */
  removePreference(key: string): string;
  /**
   * Queued, but getDropdownSize() returns the requested size at once, before it is
   * applied. A no-op in a ReactiveWebView, where getDropdownSize() is always 0.5 x 1.0.
   */
  setDropdownSize(width: string, height: string): void;
  getDropdownSize(): string;
  /** Queued: getNavVisible() can still return the old value. */
  setNavVisible(visible: boolean): void;
  getNavVisible(): string;
  /** Queued. Absent on bridges at or below 0.4.0. */
  closeDropdown?(): void;
  /** Absent on bridges at or below 0.4.0. */
  setBackHandlerEnabled?(enabled: boolean): void;
  /** Absent on bridges at or below 0.6.0. */
  enableBackPressAnswers?(): void;
  /** Absent on bridges at or below 0.6.0. */
  answerBackPress?(id: number, handled: boolean): void;
  /** Queued. "true" means the marker was found and an iconUri was given. */
  setMarkerIcon(uid: string, optionsJson: string): string;
  /** Queued. "true" means this plugin had not created that name yet and the parent, if any, was found. */
  createMapGroup(name: string, parentName: string): string;
  /** Queued. "true" means this plugin had created the group. */
  removeMapGroup(name: string): string;
  /** Queued. "true" means the group was found. */
  setGroupVisible(name: string, visible: string): string;

  // Shapes
  /** Queued, like the other add methods here: returns the UID before the shape is on the map. */
  addShape(optionsJson: string): string;
  addCircle(optionsJson: string): string;
  addEllipse(optionsJson: string): string;
  addRectangle(optionsJson: string): string;
  /** Queued. "true" means the shape was found. */
  updateShape(uid: string, optionsJson: string): string;
  /** Queued. "true" means the shape was found. */
  removeShape(uid: string): string;
  getPluginShapes(): string;

  // Routes
  /** Queued. Returns the UID before the route is on the map. */
  addRoute(optionsJson: string): string;
  /** Queued. "true" means the route was found. */
  updateRoute(uid: string, optionsJson: string): string;
  /** Queued. "true" means the route was found. */
  addWaypoint(routeUid: string, optionsJson: string): string;
  /** Queued. "true" means the route was found, not that it has this waypoint. */
  removeWaypoint(routeUid: string, waypointUid: string): string;
  /** Queued. "true" means the route was found. */
  removeRoute(uid: string): string;
  getPluginRoutes(): string;

  // Navigation
  /** Queued. "true" means the route was found: getNavigationState() can still be the old state. */
  startNavigation(routeUid: string, optionsJson: string): string;
  /** Queued. "true" does not mean a route was being navigated. */
  stopNavigation(): string;
  getNavigationState(): string;

  // Contacts
  subscribeContacts(): void;
  unsubscribeContacts(): void;

  // Chat
  subscribeChat(): void;
  unsubscribeChat(): void;
  sendChatMessage(conversationId: string, text: string): void;
  getChatHistory(conversationId: string, limit: number): string;
  getConversations(): string;
  openConversation(contactUid: string): void;

  // Geofence
  createGeofence(optionsJson: string): string;
  removeGeofence(shapeUid: string): void;
  dismissGeofenceAlert(fenceUid: string, itemUid: string): void;

  // Custom bridges' async methods. Internal: see bridge/async.ts.
  /** Cancels the last page's calls. Absent on bridges at or below 0.6.0. */
  startAsyncPage?(token: string): string;
  /** Returns "" if the call was started, else why not. Absent on bridges at or below 0.6.0. */
  callAsync?(token: string, id: number, bridge: string, method: string, argsJson: string): string;
}

declare global {
  interface Window {
    _atak?: NativeBridge;
    __atakBridge?: {
      emit(event: string, data: unknown): void;
    };
    __atakAsync?: {
      settle(token: string, id: number, ok: boolean, value: unknown): void;
    };
  }
}
