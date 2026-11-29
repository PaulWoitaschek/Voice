#!/usr/bin/env node
import { writeFileSync } from "node:fs";
import { fail } from "./lib/cli.ts";

const OUT_DIR = "core/ui/src/main/res/drawable";
const BASE_URL = "https://fonts.gstatic.com/render/v1";

type Option = "rounded" | "filled" | "mirrored" | "play";

const ICONS: [string, ...Option[]][] = [
  ["add"],
  ["analytics"],
  ["arrow_back", "mirrored"],
  ["arrow_drop_down"],
  ["arrow_forward", "mirrored"],
  ["audio_file"],
  ["auto_awesome"],
  ["bedtime"],
  ["bedtime", "filled"],
  ["bedtime_off"],
  ["book"],
  ["bookmark"],
  ["bookmark_add"],
  ["bug_report"],
  ["check"],
  ["check_circle"],
  ["chevron_left", "mirrored"],
  ["chevron_right", "mirrored"],
  ["close"],
  ["cloud"],
  ["cloud_done"],
  ["cloud_off"],
  ["coffee"],
  ["collections_bookmark"],
  ["construction"],
  ["content_cut"],
  ["contrast", "mirrored"],
  ["crop"],
  ["delete"],
  ["dns"],
  ["done"],
  ["download"],
  ["download_done"],
  ["edit"],
  ["emoji_food_beverage"],
  ["equalizer", "rounded", "filled"],
  ["error"],
  ["expand_more"],
  ["fast_forward"],
  ["fast_rewind"],
  ["favorite"],
  ["folder"],
  ["format_quote"],
  ["forum"],
  ["forward_media"],
  ["headphones"],
  ["help", "mirrored"],
  ["history"],
  ["hive"],
  ["hourglass_empty"],
  ["image"],
  ["image_search"],
  ["keyboard_arrow_down"],
  ["laptop_mac"],
  ["library_books", "mirrored"],
  ["light_mode"],
  ["lightbulb"],
  ["lock_open"],
  ["logout", "mirrored"],
  ["mail", "play"],
  ["mic"],
  ["more_vert"],
  ["network_cell"],
  ["not_started"],
  ["palette"],
  ["pause"],
  ["pause", "rounded", "filled"],
  ["person"],
  ["play_arrow"],
  ["play_arrow", "rounded", "filled"],
  ["remove"],
  ["replay"],
  ["schedule"],
  ["search"],
  ["search_off"],
  ["settings"],
  ["skip_next"],
  ["skip_previous"],
  ["smartphone"],
  ["sort", "mirrored"],
  ["speed"],
  ["star", "play"],
  ["swap_horiz"],
  ["sync"],
  ["touch_app"],
  ["undo", "mirrored"],
  ["vibration"],
  ["view_list", "mirrored"],
  ["visibility"],
  ["visibility_off"],
  ["volume_up", "mirrored"],
  ["volunteer_activism"],
];

async function icon(name: string, options: Option[]) {
  const style = options.includes("rounded") ? "Rounded" : "Outlined";
  const fill = options.includes("filled") ? 1 : 0;
  let attributes = "";
  if (options.includes("mirrored")) {
    // For the icons that Google marks as auto mirrored, so they point the right way in
    // right-to-left layouts.
    attributes = '\n    android:autoMirrored="true"';
  }
  if (options.includes("play")) {
    // Lint only checks the foss build, which doesn't show these icons.
    attributes = '\n    xmlns:tools="http://schemas.android.com/tools"\n    tools:ignore="UnusedResources"';
  }
  const suffix = (style === "Rounded" ? "_rounded" : "") + (fill === 1 ? "_filled" : "");
  const url = `${BASE_URL}/Material+Symbols+${style}/24dp/${name}.xml?var=opsz,wght,FILL,GRAD,ROND@24,400,${fill},0,50`;
  const response = await fetch(url);
  if (!response.ok) {
    fail(`${url} failed with ${response.status}.`);
  }
  const xml = (await response.text()).replace(/\n+$/, "");
  writeFileSync(`${OUT_DIR}/ic_${name}${suffix}.xml`, `${xml.replace('android:viewportHeight="24">', `android:viewportHeight="24"${attributes}>`)}\n`);
}

try {
  for (const [name, ...options] of ICONS) {
    await icon(name, options);
  }
} catch (error) {
  console.error((error as Error).message);
  process.exitCode = 1;
}
