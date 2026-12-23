import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from cleanup_images import candidates


class RetentionTest(unittest.TestCase):
    def test_only_unused_recorded_images_outside_both_releases(self):
        with tempfile.TemporaryDirectory() as tmp:
            def release(name, app, team):
                directory = Path(tmp, name)
                directory.mkdir()
                (directory / "image").write_text(f"repo@sha256:{app}\n")
                (directory / "team-image").write_text(f"resume-team:{team * 64}\n")
                return directory

            current = release("current", "new", "a")
            previous = release("previous", "rollback", "b")
            release("older", "old", "a")
            release("oldest", "untagged", "c")
            release("still-in-use", "used", "d")
            images = [
                f"repo {'a'*40} sha256:new new-id",
                "repo <none> sha256:rollback previous-id",
                f"repo {'b'*40} sha256:old old-id",
                "repo <none> sha256:untagged anonymous-id",
                f"repo {'d'*40} sha256:used used-id",
                "repo <none> sha256:runtime base-id",
                f"other {'b'*40} sha256:old other-id",
                "repo postgres-16 sha256:old postgres-id",
                "resume-team live sha256:alias live-id",
                *[f"resume-team {tag*64} sha256:{tag} {tag}" for tag in "abcde"],
            ]
            with patch("cleanup_images.docker", side_effect=[
                ["new-id", "a", "previous-id", "b"], ["container"], ["used-id", "d"], images
            ]):
                self.assertEqual(list(candidates(current, previous)), [
                    "repo:" + "b"*40, "repo@sha256:untagged", "resume-team:" + "c"*64,
                ])


if __name__ == "__main__":
    unittest.main()
