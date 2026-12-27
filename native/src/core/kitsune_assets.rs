//! Static resource layouts used by Kitsune modules. Keep this policy shared
//! with the manager's ZIP inspector. Other modules use Magisk's normal layout.
pub(super) const PARTITIONS: &str = include_str!("../../../kitsune/asset-roots.txt");
const FOLDERS: &str = include_str!("../../../kitsune/asset-folders.txt");
const EXTENSIONS: &str = include_str!("../../../kitsune/asset-types.txt");

pub(super) fn allowed(name: &str, depth: u8, directory: bool, file: bool) -> bool {
    if depth >= 16
        || name.starts_with('.')
        || name.contains('\\')
        || name.chars().any(char::is_control)
    {
        return false;
    }
    if depth == 0 {
        return directory && FOLDERS.lines().any(|folder| folder == name);
    }
    directory
        || (file
            && name.rsplit_once('.').is_some_and(|(_, ext)| {
                EXTENSIONS
                    .lines()
                    .any(|suffix| ext.eq_ignore_ascii_case(suffix))
            }))
}
