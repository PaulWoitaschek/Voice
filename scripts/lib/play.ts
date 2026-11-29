import { androidpublisher, type androidpublisher_v3, auth } from "@googleapis/androidpublisher";
import { existsSync, readFileSync } from "node:fs";
import { fail } from "./cli.ts";

export type Play = androidpublisher_v3.Androidpublisher;

export function playApi(serviceAccount: string): Play {
  if (!existsSync(serviceAccount)) {
    fail(`${serviceAccount} doesn't exist.`);
  }
  const { client_email, private_key } = JSON.parse(readFileSync(serviceAccount, "utf8"));
  const credentials = new auth.JWT({ email: client_email, key: private_key, scopes: ["https://www.googleapis.com/auth/androidpublisher"] });
  return androidpublisher({ version: "v3", auth: credentials });
}

export async function call<T>(request: Promise<{ data: T }>): Promise<T> {
  try {
    return (await request).data;
  } catch (error) {
    const status = (error as { status?: number }).status;
    if (status === undefined) {
      throw error;
    }
    fail(`Google Play answered ${status}: ${(error as Error).message}`);
  }
}

export async function inEdit(play: Play, packageName: string, dryRun: boolean, work: (editId: string) => Promise<void>) {
  const editId = (await call(play.edits.insert({ packageName }))).id!;
  await work(editId);
  if (dryRun) {
    await call(play.edits.validate({ packageName, editId }));
    await call(play.edits.delete({ packageName, editId }));
    console.log("Google Play accepts the changes. This was a dry run, so nothing was saved.");
  } else {
    await call(play.edits.commit({ packageName, editId }));
    console.log("Saved the changes on Google Play.");
  }
}
