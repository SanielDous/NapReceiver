# Additional permission under GNU GPL version 3 section 7

NapReceiver is licensed under the GNU General Public License, version 3 or
(at your option) any later version (`GPL-3.0-or-later`, see [LICENSE](LICENSE)),
with the following additional permission:

> If you modify this Program, or any covered work, by linking or combining it
> with the Google Play Billing Library or with Google Play services libraries
> (or modified versions of those libraries that expose the same interfaces),
> containing parts covered by the terms of those libraries' licenses, the
> licensors of this Program grant you additional permission to convey the
> resulting work. The Corresponding Source for a non-source form of such a
> combination shall include the source code for the parts of this Program
> and of any other covered work used in it, but is not required to include
> the source code of the named libraries.

This permission exists so that the `play` build variant could ship with Google's
proprietary billing components, including contributions from third parties,
without a contributor licence agreement. It is not used at the moment: the
`play` variant is sold as a paid app on Google Play and, like the `foss`
variant, contains no proprietary components. It stays so that a later change of
the price model remains possible. The `foss` build variant never contains
proprietary components.

You may remove this additional permission from your own copies as described in
section 7 of the GPL.

_Status: draft wording. It will be reviewed before the first outside
contribution is accepted._
